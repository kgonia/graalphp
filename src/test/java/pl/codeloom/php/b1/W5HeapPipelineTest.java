package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Array;
import pl.codeloom.php.b1.runtime.B1ClassDecl;
import pl.codeloom.php.b1.runtime.B1RequestContext;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W5-5.2: the heap and compile pipeline. The cycle collector buffers no node that holds nothing counted (zend_gc
 * would: the order it would have buffered it in is kept as a stamp), collects without allocating per node, and a
 * worker collects at a request's end past 1,000 roots. Contexts sharing a code cache share the built-in classes,
 * the classes extending them and folded static defaults; a cached file is read again only when it changed.
 * Expected outputs are PHP 8.5.13's.
 */
class W5HeapPipelineTest {
    /** Runs script in a fresh context (sharing cache when not null) without the request's shutdown; the context. */
    private static B1RequestContext run(Path script, B1CodeCache cache, ByteArrayOutputStream out) {
        B1RequestContext ctx = new B1RequestContext(out);
        if (cache != null) ctx.shareCode(cache);
        B1Compiler.runScript(ctx, script, 7500);
        return ctx;
    }
    private static String runToEnd(Path script, B1CodeCache cache) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = run(script, cache, out);
        ctx.shutdown();
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        return out.toString(StandardCharsets.UTF_8);
    }
    private static Object classDef(B1RequestContext ctx, String lower) throws Exception {
        Method find = B1RequestContext.class.getDeclaredMethod("classDefinition", String.class);
        find.setAccessible(true);
        return find.invoke(ctx, lower);
    }

    /** A node dropped while it held nothing counted is not buffered; one that later becomes part of a cycle is
     * still found (its later drop buffers it), and its garbage is collected in the order zend_gc buffered it. */
    @Test void acyclicDropsSkipTheBufferLateTaintStaysSound(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("taint.php");
        Files.writeString(script, """
                <?php
                #[AllowDynamicProperties]
                class Dtor { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "dtor {$this->n}\\n"; } }
                $a = new stdClass(); $b = $a; unset($b); $a->self = $a; $a->d = new Dtor('late'); unset($a);
                gc_collect_cycles();
                echo "collected\\n";
                $s = new Dtor('s'); $s2 = $s; unset($s2);
                $r = new Dtor('r'); $r->self = $r; $r2 = $r; unset($r2);
                $s->self = $s;
                unset($r, $s);
                gc_collect_cycles();
                $p = [new Dtor('in-array')]; $q = $p; unset($q); $p[] = &$p; unset($p);
                gc_collect_cycles();
                echo "end\\n";
                """);
        assertEquals("dtor late\ncollected\ndtor s\ndtor r\ndtor in-array\nend\n", runToEnd(script, null));

        Path scalars = dir.resolve("scalars.php");
        Files.writeString(scalars, """
                <?php
                $keep = [];
                for ($i = 0; $i < 100; $i++) { $o = new stdClass(); $o->n = $i; $o->s = "x$i"; $keep[] = $o; $c = [1, 2]; $d = $c; }
                unset($o, $c, $d);
                $cyclic = new stdClass(); $cyclic->self = $cyclic; unset($cyclic);
                """);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = run(scalars, null, out);
        assertEquals(1, ctx.gcRootCount(), "only the cycle's object is a possible root");
        ctx.shutdown();
        assertEquals(0, ctx.gcRootCount());
    }

    /** Bacon-Rajan over the collector's own arrays: a WeakMap entry is an edge from its key to its value
     * (ephemeron), so a key held only by its own value is garbage, a key held elsewhere keeps its value. Large
     * rounds reuse the scratch arrays. */
    @Test void inlineCollectorKeepsWeakMapEphemeronsExact(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("weak.php");
        Files.writeString(script, """
                <?php
                #[AllowDynamicProperties]
                class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "dtor {$this->n}\\n"; } }
                $wm = new WeakMap();
                $k = new D('key'); $v = new D('value'); $v->k = $k; $wm[$k] = $v; unset($v);
                $k2 = $k; unset($k2); unset($k);
                gc_collect_cycles(); echo "entries ", count($wm), "\\n";
                $k = new D('key2'); $wm[$k] = [$k]; unset($k);
                gc_collect_cycles(); echo "entries ", count($wm), "\\n";
                $k = new D('kept'); $v = new D('v-kept'); $v->k = $k; $wm[$k] = $v; unset($v);
                gc_collect_cycles(); echo "entries ", count($wm), "\\n";
                unset($k);
                gc_collect_cycles(); echo "entries ", count($wm), "\\n";
                $t = 0;
                for ($round = 0; $round < 3; $round++) {
                  for ($i = 0; $i < 25000; $i++) { $o = new stdClass(); $o->self = $o; $o->a = [$o]; }
                  unset($o);
                  gc_collect_cycles();
                  $t++;
                }
                echo "rounds $t\\n";
                echo "end\\n";
                """);
        assertEquals("""
                dtor key
                dtor value
                entries 0
                dtor key2
                entries 0
                entries 1
                dtor kept
                dtor v-kept
                entries 0
                rounds 3
                end
                """, runToEnd(script, null));
    }

    /** A worker request that leaves more than 1,000 possible roots collects them before it ends: their destructors
     * run inside it (their output is its response's); fewer wait for a later collection. */
    @Test void workerCollectsAtTheRequestBoundary(@TempDir Path dir) throws Exception {
        Path docroot = Files.createDirectories(dir.resolve("public"));
        // the request names a file (php -S routing); the worker's handler runs for it
        Files.writeString(docroot.resolve("index.php"), "<?php\n");
        Path script = dir.resolve("worker.php");
        Files.writeString(script, """
                <?php
                #[AllowDynamicProperties]
                class Node { public static $gone = 0; function __destruct() { self::$gone++; } }
                #[AllowDynamicProperties]
                class Loud { function __destruct() { echo "loud gone\\n"; } }
                return function () {
                    echo Node::$gone, "\\n";
                    $n = (int) ($_GET['n'] ?? 0);
                    for ($i = 0; $i < $n; $i++) { $o = new Node(); $o->self = $o; }
                    unset($o);
                    if (isset($_GET['loud'])) { $l = new Loud(); $l->self = $l; unset($l); }
                };
                """);
        B1HttpMain server = B1HttpMain.start(new B1HttpMain.Config("127.0.0.1", 0, 1, docroot.toRealPath(),
                B1HttpMain.Mode.WORKER, script.toRealPath(), 7500, false, null, 0, Map.of("display_errors", "0")));
        HttpClient client = HttpClient.newHttpClient();
        try {
            assertEquals("0\nloud gone\n", get(client, server, "/?n=1500&loud=1"));
            assertEquals("1500\n", get(client, server, "/?n=500"));
            assertEquals("1500\n", get(client, server, "/"), "500 roots wait for a later collection");
        } finally {
            B1HttpMain.Summary summary = server.close();
            assertTrue(summary.clean(), summary.toString());
        }
    }
    private static String get(HttpClient client, B1HttpMain server, String path) throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return response.body();
    }

    /** Contexts sharing a cache share the built-in classes, so a class extending one (or implementing a built-in
     * interface) links once for all of them; workers doing so at once each see PHP's behaviour. */
    @Test void builtinClassesAndTheirSubclassesAreShared(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("sub.php");
        Files.writeString(script, """
                <?php
                class MyEx extends Exception {}
                class Bag implements ArrayAccess {
                    private array $items = [];
                    public function offsetExists($o): bool { return isset($this->items[$o]); }
                    public function offsetGet($o): mixed { return $this->items[$o] ?? null; }
                    public function offsetSet($o, $v): void { $this->items[$o] = $v; }
                    public function offsetUnset($o): void { unset($this->items[$o]); }
                }
                try { throw new MyEx('boom', 7); } catch (Exception $e) { echo get_class($e), ' ', $e->getMessage(), ' ', $e->getCode(), "\\n"; }
                $b = new Bag(); $b['k'] = 'v'; echo $b['k'], isset($b['x']) ? ' x' : ' -', "\\n";
                """);
        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream out1 = new ByteArrayOutputStream(), out2 = new ByteArrayOutputStream();
        B1RequestContext one = run(script, cache, out1), two = run(script, cache, out2);
        assertEquals("MyEx boom 7\nv -\n", out1.toString(StandardCharsets.UTF_8));
        assertEquals(out1.toString(StandardCharsets.UTF_8), out2.toString(StandardCharsets.UTF_8));
        for (String name : List.of("exception", "arrayaccess", "stdclass", "generator", "closure", "myex", "bag"))
            assertSame(classDef(one, name), classDef(two, name), name);
        B1RequestContext alone = new B1RequestContext(new ByteArrayOutputStream());
        assertNotSame(classDef(one, "exception"), classDef(alone, "exception"), "a context without the cache links its own");
        one.shutdown();
        two.shutdown();
        alone.shutdown();

        int workers = 8;
        CyclicBarrier together = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        B1CodeCache racing = new B1CodeCache();
        try {
            List<Future<String>> runs = new ArrayList<>();
            for (int w = 0; w < workers; w++) runs.add(pool.submit(() -> {
                together.await();
                StringBuilder all = new StringBuilder();
                for (int i = 0; i < 20; i++) all.append(runToEnd(script, racing));
                return all.toString();
            }));
            for (Future<String> run : runs) assertEquals("MyEx boom 7\nv -\n".repeat(20), run.get());
        } finally { pool.shutdownNow(); }
    }

    /** A static default of literals and concatenations (__DIR__ . '/x.php', Composer's $classMap) is folded when
     * the class is linked: one frozen array the contexts sharing the cache share, copied by the one writing it. */
    @Test void foldedStaticDefaultsAreSharedAndCopiedOnWrite(@TempDir Path dir) throws Exception {
        Path lib = dir.resolve("map.php");
        Files.writeString(lib, """
                <?php
                class ComposerStaticInit {
                    public static $classMap = array(
                        'App\\\\Kernel' => __DIR__ . '/x.php',
                        'App\\\\' . 'Other' => __DIR__ . '/..' . '/src/Other.php',
                        'n' => 'v' . 1 . true . null,
                    );
                }
                """);
        Path writer = dir.resolve("writer.php");
        Files.writeString(writer, """
                <?php
                require_once __DIR__ . '/map.php';
                ComposerStaticInit::$classMap['added'] = 'w';
                echo count(ComposerStaticInit::$classMap), "\\n";
                """);
        Path reader = dir.resolve("reader.php");
        Files.writeString(reader, """
                <?php
                require_once __DIR__ . '/map.php';
                foreach (ComposerStaticInit::$classMap as $k => $v) echo $k, ' => ', $v, "\\n";
                """);
        // __DIR__ is the file's logical name: '/'-separated as php-src names it on POSIX
        String base = dir.toRealPath().toString().replace('\\', '/');
        String expected = "App\\Kernel => " + base + "/x.php\nApp\\Other => " + base + "/../src/Other.php\nn => v11\n";
        B1CodeCache cache = new B1CodeCache();
        assertEquals("4\n", runToEnd(writer, cache));
        assertEquals(expected, runToEnd(reader, cache), "the writer's copy is its own");
        assertEquals(expected, runToEnd(reader, cache));

        B1ClassDecl decl = null;
        for (B1Compiler.CompiledFile file : cache.files())
            for (B1ClassDecl c : file.classes()) decl = c;
        assertNotNull(decl);
        java.lang.reflect.Field props = B1ClassDecl.class.getDeclaredField("props");
        props.setAccessible(true);
        Object initial = ((List<?>) props.get(decl)).stream().map(p -> ((B1ClassDecl.Prop) p).initial()).findFirst().orElseThrow();
        assertInstanceOf(B1Array.class, initial, "folded when linked, not deferred to each request");
        assertEquals(3, ((B1Array) initial).size(), "the shared default is unchanged by the writer");
    }

    /** A cached file is stat'ed, not read, when it is included again; a change to it (size or modification time)
     * reads and links it again. *_once of a file already included reads nothing. */
    @Test void cachedFilesAreReadOnlyWhenTheyChange(@TempDir Path dir) throws Exception {
        Path lib = dir.resolve("lib.php");
        Files.writeString(lib, "<?php return 'v1';\n");
        Path main = dir.resolve("main.php");
        Files.writeString(main, """
                <?php
                echo require_once __DIR__ . '/lib.php', "\\n";
                var_dump(require_once __DIR__ . '/lib.php');
                var_dump(include_once __DIR__ . '/lib.php');
                """);
        B1CodeCache cache = new B1CodeCache();
        assertEquals("v1\nbool(true)\nbool(true)\n", runToEnd(main, cache));
        assertEquals(2, cache.fileReads(), "main.php and lib.php, once each");
        long linked = cache.size();
        assertEquals("v1\nbool(true)\nbool(true)\n", runToEnd(main, cache));
        assertEquals(2, cache.fileReads(), "unchanged files are not read again");
        assertEquals(linked, cache.size());

        Files.writeString(lib, "<?php return 'version 2';\n");
        assertEquals("version 2\nbool(true)\nbool(true)\n", runToEnd(main, cache));
        assertEquals(3, cache.fileReads(), "the changed file is read again, the other is not");
        assertEquals(linked + 1, cache.size());
    }

    /** P1 regression: unpacked items, PHP_INT_MAX append, and inexact float keys are not eagerly folded into blobs. */
    @Test void foldedArrayDefaultsRespectUnpackMaxKeyAndFloatDeprecation(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("edge_defaults.php");
        Files.writeString(script, """
                <?php
                class U {
                    public static $a = [...['a' . 'b']];
                    const C = [...['x' . 'y']];
                }
                class M {
                    public static $a = [9223372036854775807 => 1, 'a' . 'b'];
                }
                class F {
                    public static $a = [1.5 => 'a' . 'b'];
                }
                echo implode(',', U::$a), '|', implode(',', U::C), "\\n";
                try {
                    var_dump(M::$a);
                } catch (Error $e) {
                    echo "caught_max\\n";
                }
                $deprecations = 0;
                set_error_handler(function($no) use (&$deprecations) {
                    if ($no === E_DEPRECATED) $deprecations++;
                    return true;
                });
                echo F::$a[1], '|', $deprecations, "\\n";
                restore_error_handler();
                """);
        assertEquals("ab|xy\ncaught_max\nab|1\n", runToEnd(script, new B1CodeCache()));
    }
}
