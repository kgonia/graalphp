package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Array;
import pl.codeloom.php.b1.runtime.B1Bytes;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1Ref;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static pl.codeloom.php.ir.IrUnit.*;

/**
 * exp018's hot-path fixes, against the pinned PHP 8.5.13 oracle in each emitter mode:
 * <ul>
 * <li>B1Object#drop skips the collector for a scalar object stamped this epoch, but a WeakMap key (its entry is an
 * ephemeron edge) is counted for good and always reaches it;</li>
 * <li>B1Array#dimBytes reads the position a preceding isset() or array_key_exists() cached in the request context;
 * the hashed probe checks slot s for an equal key before probing on; B1Bytes#sameKey rejects a scan's keys early, on
 * the hash too when B1Bytes#sealedKey computed it (a value's sealed() does not);</li>
 * <li>B1Analysis: casts and backslash-qualified builtins are scalar, a foreach key is a scalar CV only over a proven
 * array.</li>
 * </ul>
 */
class Exp018HotPathFixesTest {

    // ---------------------------------------------------------------- B1Object#drop, B1CycleCollector, WeakMap

    /** A scalar object dropped many times in one epoch, then a WeakMap key whose value holds it (a cycle through the
     * map's entry), collected across epochs: gc_collect_cycles in between, a key kept alive elsewhere, a key leaving its
     * map, a clone of a former key, and objects that stay scalar. */
    @Test void scalarObjectDroppedRepeatedlyThenAWeakMapKeyOnACycle() throws Exception {
        assertLikePhp(DROP_WEAK_PHP, DROP_WEAK_OUT);
    }

    /** A scalar object stamped by its drops whose destructor resurrects it into a static property, dropped again in the
     * same epoch and across collections, then a WeakMap key held by its own value; and a cycle resurrected into a
     * global by its destructor during a collection, then a key. PHP calls each destructor once. */
    @Test void stampedScalarObjectResurrectedThenAWeakMapKey() throws Exception {
        assertLikePhp(RESURRECT_PHP, RESURRECT_OUT);
    }

    // ---------------------------------------------------------------- B1Array#dimBytes and ctx's lookup cache

    /** Literal-key reads after isset() and array_key_exists(): hits, misses (warned once per read), null values (no
     * warning), the empty key, same-length keys, numeric strings; in small (scanned) and hashed arrays, literal and
     * built at run time; the array changed after the lookup (insert, removal, reinsert, overwrite, a reference made and
     * written through, a copy, sorting, shifting, emptied and refilled); keys equal to a literal but other instances,
     * and keys built by appending. */
    @Test void literalKeyReadsAfterIssetAndArrayKeyExists() throws Exception {
        assertLikePhp(DIM_CACHE_PHP, DIM_CACHE_OUT);
    }

    /** dimBytes reads the position isset() cached (a position poisoned in the cache shows that it is read) for as long
     * as the array's version stays: an insert, a removal and a reinsert move on. A null value is a hit (no warning); a
     * cached miss warns; a numeric string's miss is not cached, since an append that adds its key keeps the version. */
    @Test void dimBytesReadsTheCachedPositionUntilTheArrayChanges() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        B1Bytes k = B1Bytes.ofUtf8("k"), x = B1Bytes.ofUtf8("x"), n = B1Bytes.ofUtf8("n"), zz = B1Bytes.ofUtf8("zz");
        B1Array a = new B1Array(0);
        a.put(ctx, B1Bytes.ofUtf8("k"), 1L); // another instance than k: found by its bytes
        a.put(ctx, x, 2L);
        a.put(ctx, n, null);

        assertTrue(ctx.issetDimBytes(a, k));
        assertEquals(0, lastPos(ctx));
        lastPos(ctx, 1);
        assertEquals(2L, ctx.dimBytes(a, k, false), "the cached position is read");
        assertTrue(ctx.issetDimBytes(a, k));
        lastPos(ctx, 1);
        a.put(ctx, B1Bytes.ofUtf8("new"), 3L);
        assertEquals(1L, ctx.dimBytes(a, k, false), "an insert bumps the version");

        assertTrue(ctx.issetDimBytes(a, x));
        a.put(ctx, x, 20L);
        assertEquals(20L, ctx.dimBytes(a, x, false), "an overwrite keeps the position");

        assertFalse(ctx.issetDimBytes(a, n));
        assertEquals(2, lastPos(ctx), "isset() of a null value caches its position");
        assertNull(ctx.dimBytes(a, n, false));
        assertEquals("", out.toString(StandardCharsets.UTF_8), "a null value is no miss");

        assertFalse(ctx.issetDimBytes(a, zz));
        assertEquals(-1, lastPos(ctx), "a non-numeric miss is cached");
        assertNull(ctx.dimBytes(a, zz, false));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("Undefined array key \"zz\""), out.toString(StandardCharsets.UTF_8));
        assertFalse(ctx.issetDimBytes(a, zz));
        a.put(ctx, zz, 4L);
        assertEquals(4L, ctx.dimBytes(a, zz, false), "the cached miss ends with the insert");

        assertTrue(ctx.issetDimBytes(a, k));
        a.remove(ctx, k);
        out.reset();
        assertNull(ctx.dimBytes(a, k, true));
        assertEquals("", out.toString(StandardCharsets.UTF_8));
        assertFalse(ctx.issetDimBytes(a, k));
        a.put(ctx, k, 5L);
        assertEquals(5L, ctx.dimBytes(a, k, false), "removed and inserted again");

        assertTrue(ctx.issetDimBytes(a, x));
        B1Ref ref = reference(a, ctx, x);
        ref.set(ctx, 30L);
        assertEquals(30L, ctx.dimBytes(a, x, false), "written through a reference made after isset()");
        ref.set(ctx, null);
        assertFalse(ctx.issetDimBytes(a, x));
        assertNull(ctx.dimBytes(a, x, false));
        assertEquals("", out.toString(StandardCharsets.UTF_8));

        B1Array list = new B1Array(0);
        for (long i = 0; i < 7; i++) list.put(ctx, i, Long.valueOf(i));
        B1Bytes seven = B1Bytes.ofUtf8("7"), value = B1Bytes.ofUtf8("seven");
        assertFalse(ctx.issetDimBytes(list, seven));
        list.put(ctx, 7L, value);
        assertSame(value, ctx.dimBytes(list, seven, false), "a numeric miss is not cached");
        B1Object.release(ctx, a);
        B1Object.release(ctx, list);
    }

    /** sealed() leaves a value's hash uncomputed (a long string is not hashed for nothing); sealedKey() computes a
     * key's. freeze() seals its keys with sealedKey() and its values with sealed(). */
    @Test void sealedKeyHashesKeysAndSealedLeavesValues() throws Exception {
        B1Bytes value = B1Bytes.ofUtf8("a long value ".repeat(400)), key = B1Bytes.ofUtf8("post_content");
        assertSame(value, seal("sealed", value));
        assertEquals(0, hash(value), "sealed() does not hash");
        assertSame(key, seal("sealedKey", key));
        assertNotEquals(0, hash(key), "sealedKey() hashes");

        B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Bytes column = B1Bytes.ofUtf8("option_value"), blob = B1Bytes.ofUtf8("x".repeat(4096));
        B1Array row = new B1Array(0);
        row.put(ctx, column, blob);
        row.freeze();
        assertNotEquals(0, hash(column), "a frozen array's key");
        assertEquals(0, hash(blob), "a frozen array's value");
    }

    // ---------------------------------------------------------------- B1Analysis: scalar CVs

    /** (int), (float), (string) and (bool) make scalars, (array) and (object) do not; \strlen, \is_array and \sprintf
     * are the builtins, strlen in a namespace and \Ns\strlen are not (Ns\strlen returns an object here). */
    @Test void castsAndBackslashQualifiedBuiltinsAreScalar() throws Exception {
        IrUnit unit = unit(NS_CALLS_PHP);
        assertEquals(Set.of("b", "f", "i", "s"), scalarCvs(unit, "Ns\\casts"));
        assertEquals(Set.of("g", "s", "t"), scalarCvs(unit, "Ns\\calls"));
        assertLikePhp(NS_CALLS_PHP, NS_CALLS_OUT);
    }

    /** A foreach key is a scalar CV over proven arrays only: an Iterator, an IteratorAggregate or a generator can yield
     * an object key with a destructor, which must be released when the next key replaces it. (A CV sent to a call may
     * be bound by reference there, so over_arrays iterates array_keys($b), not array_keys($a).) */
    @Test void foreachKeysAreScalarOnlyOverProvenArrays() throws Exception {
        IrUnit unit = unit("""
                <?php
                function over_arrays(array $a, array $b) {
                    foreach ($a as $k => $v) {}
                    foreach (['x' => 1, 2 => 2] as $k2 => $v2) {}
                    foreach (array_keys($b) as $k3 => $v3) {}
                    return [$k, $k2, $k3, $v, $v2, $v3];
                }
                function over_objects($it, array $a) {
                    foreach ($it as $k => $v) {}
                    foreach ($a as $k2 => $v2) {}
                    foreach ($it as $k2 => $v2) {}
                    foreach ($a as $k3 => $v3) {}
                    $k3 = new stdClass;
                    return [$k, $k2, $k3];
                }
                function untyped($a) { foreach ($a as $k => $v) {} return $k; }
                function caught(array $a) {
                    foreach ($a as $e => $v) {}
                    try { throw new Exception('x'); } catch (Exception $e) {}
                    return $e;
                }
                """);
        assertEquals(Set.of("k", "k2", "k3"), scalarCvs(unit, "over_arrays"));
        assertEquals(Set.of(), scalarCvs(unit, "over_objects"));
        assertEquals(Set.of(), scalarCvs(unit, "untyped"));
        assertEquals(Set.of(), scalarCvs(unit, "caught"));
        assertLikePhp(EACH_KEYS_PHP, EACH_KEYS_OUT);
    }

    /** One CV as a foreach's key and value over a proven array of objects is no scalar CV: the value is bound before
     * the key replaces it. Nor is a proven array's key CV assigned an object. Their objects are released on time. */
    @Test void foreachKeyAlsoTheValueOrAssignedAnObject() throws Exception {
        IrUnit unit = unit(SAME_CV_PHP);
        for (String name : List.of("same_cv", "value_then_key")) {
            IrFunction f = function(unit, name);
            assertEquals(Set.of("a"), names(f, B1Analysis.facts(B1CfgLowerer.lower(f)).arrayCvs()), name + ": $a is a proven array");
            assertEquals(Set.of(), scalarCvs(unit, name), name);
        }
        assertLikePhp(SAME_CV_PHP, SAME_CV_OUT);
    }

    /** An array parameter rebound through the dynamic scope ($$name, extract()) to an Iterator with object keys: such
     * a body has no static facts (B1Analysis.facts alone would make its key CV scalar), and the keys are released on
     * time. */
    @Test void dynamicScopeLeavesTheBodyWithoutFacts() throws Exception {
        IrUnit unit = unit(DYN_SCOPE_PHP);
        for (String name : List.of("by_variable_variable", "by_extract"))
            assertFalse(B1Analysis.factsEligible(B1CfgLowerer.lower(function(unit, name))), name);
        assertLikePhp(DYN_SCOPE_PHP, DYN_SCOPE_OUT);
    }

    // ---------------------------------------------------------------- helpers

    private static final String ORACLE_IMAGE = "php@sha256:dbf32b33595283b79fd1a37ebc1614bdf1b83d3750daad9a57d67dbb9b96ec16";
    /** Emitter modes besides the default: outlined regions (a small budget) and the slow paths. */
    private static final String[][] MODES = {{"b1.outlineBudget", "220"}, {"b1.slow", "true"}};

    /** expected is source's output on the pinned PHP 8.5.13 oracle, and B1's in every mode (diagnostics fileless). */
    private static void assertLikePhp(String source, String expected) throws Exception {
        assertEquals(expected, fileless(oracle(source)), "PHP 8.5.13 oracle");
        assertEquals(expected, fileless(run(source)), "B1, default mode");
        for (String[] mode : MODES) {
            System.setProperty(mode[0], mode[1]);
            try {
                assertEquals(expected, fileless(run(source)), "B1, " + mode[0] + "=" + mode[1]);
            } finally {
                System.clearProperty(mode[0]);
            }
        }
    }
    private static String run(String source) throws Exception {
        Path file = Files.createTempFile("exp018-", ".php");
        try {
            Files.writeString(file, source, StandardCharsets.UTF_8);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            try {
                B1Object.release(ctx, B1Compiler.runScript(ctx, file, Integer.getInteger("b1.outlineBudget", 7500)));
            } catch (pl.codeloom.php.b1.runtime.B1Thrown thrown) {
                throw new AssertionError("Uncaught PHP throwable: " + thrown.exception + " (output so far: " + out + ")", thrown);
            }
            ctx.shutdown();
            assertEquals(0, ctx.exitStatus(), "exit status");
            assertEquals(0, ctx.liveDestructibleCount(), "leaked destructibles");
            assertEquals(0, ctx.gcRootCount(), "leaked GC roots");
            return out.toString(StandardCharsets.UTF_8);
        } finally {
            Files.deleteIfExists(file);
        }
    }
    /** The pinned PHP oracle's output for source (read from standard input). */
    private static String oracle(String source) throws Exception {
        Process oracle = new ProcessBuilder("docker", "run", "--rm", "-i", ORACLE_IMAGE, "php").redirectErrorStream(true).start();
        try (var input = oracle.getOutputStream()) { input.write(source.getBytes(StandardCharsets.UTF_8)); }
        String output = new String(oracle.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, oracle.waitFor(), output);
        return output;
    }
    private static String fileless(String output) { return output.replaceAll(" in .+? on line (\\d+)", " in FILE on line $1"); }

    private static IrUnit unit(String php) {
        return PhpIrLowerer.lowerB1File("exp018.php", php.getBytes(StandardCharsets.UTF_8), name -> false, name -> false);
    }
    private static IrFunction function(IrUnit unit, String name) {
        return unit.functions().stream().filter(fn -> fn.name().equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> new AssertionError(name + " not in " + unit.functions().stream().map(IrFunction::name).toList()));
    }
    private static Set<String> names(IrFunction f, Set<Integer> cvs) {
        return cvs.stream().map(f.locals()::get).collect(Collectors.toCollection(TreeSet::new));
    }
    /** The names of function's scalar CVs (B1Analysis.Facts#scalarCvs). */
    private static Set<String> scalarCvs(IrUnit unit, String function) {
        IrFunction f = function(unit, function);
        return names(f, B1Analysis.facts(B1CfgLowerer.lower(f)).scalarCvs());
    }

    private static int lastPos(B1RequestContext ctx) throws ReflectiveOperationException { return lastPosField().getInt(ctx); }
    private static void lastPos(B1RequestContext ctx, int pos) throws ReflectiveOperationException { lastPosField().setInt(ctx, pos); }
    private static Field lastPosField() throws ReflectiveOperationException {
        Field field = B1RequestContext.class.getDeclaredField("lastPos");
        field.setAccessible(true);
        return field;
    }
    /** B1Bytes#sealed or #sealedKey of b. */
    private static B1Bytes seal(String method, B1Bytes b) throws ReflectiveOperationException {
        Method seal = B1Bytes.class.getDeclaredMethod(method);
        seal.setAccessible(true);
        return (B1Bytes) seal.invoke(b);
    }
    /** b's cached hash, 0 while not computed. */
    private static int hash(B1Bytes b) throws ReflectiveOperationException {
        Field hash = B1Bytes.class.getDeclaredField("hash");
        hash.setAccessible(true);
        return hash.getInt(b);
    }
    /** $r = &$a[key] (B1Array#reference). */
    private static B1Ref reference(B1Array a, B1RequestContext ctx, Object key) throws ReflectiveOperationException {
        Method reference = B1Array.class.getDeclaredMethod("reference", B1RequestContext.class, Object.class);
        reference.setAccessible(true);
        return (B1Ref) reference.invoke(a, ctx, key);
    }

    // ---------------------------------------------------------------- scripts and their PHP 8.5.13 output

    private static final String DROP_WEAK_PHP = """
            <?php
            #[AllowDynamicProperties]
            class D { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "dtor {$this->n}\\n"; } }
            function hold($x) { return $x; }
            function drops($o, $times) { for ($i = 0; $i < $times; $i++) { $t = $o; unset($t); hold($o); } }

            echo "-- epoch 1: a scalar object dropped many times, then a WeakMap key held by its own value\\n";
            $s = new D('s1');
            drops($s, 5);
            $r = new D('r1'); $r->self = $r; unset($r);
            $wm = new WeakMap();
            $wm[$s] = [$s];
            drops($s, 3);
            unset($s);
            echo "collect\\n";
            gc_collect_cycles();
            echo "entries ", count($wm), "\\n";

            echo "-- epoch 2: stamped, collection ends the epoch, stamped again, then a key\\n";
            $s = new D('s2');
            drops($s, 4);
            gc_collect_cycles();
            drops($s, 4);
            $c = new D('c2'); $c->self = $c; unset($c);
            $wm[$s] = $s;
            unset($s);
            echo "collect\\n";
            gc_collect_cycles();
            echo "entries ", count($wm), "\\n";

            echo "-- epoch 3: a key kept alive elsewhere keeps its value; leaving the map later\\n";
            $k = new D('k3');
            drops($k, 2);
            $v = new D('v3'); $v->k = $k;
            $wm[$k] = $v; unset($v);
            drops($k, 2);
            gc_collect_cycles();
            echo "entries ", count($wm), "\\n";
            unset($wm[$k]);
            echo "entries ", count($wm), "\\n";
            drops($k, 3);
            $copy = clone $k; $copy->n = 'k3-clone';
            drops($copy, 3);
            unset($copy);
            unset($k);
            echo "-- epoch 4: scalar objects only, drops interleaved with collections\\n";
            $x = new D('x5'); $y = new D('y5');
            for ($round = 0; $round < 3; $round++) { drops($x, 3); drops($y, 2); gc_collect_cycles(); }
            $z = new D('z5'); $z->self = $z;
            drops($x, 1);
            unset($z);
            $m = new WeakMap(); $m[$y] = [$y, $x];
            unset($y);
            echo "collect\\n";
            gc_collect_cycles();
            echo "entries ", count($m), "\\n";
            unset($x);
            echo "end\\n";
            """;
    private static final String DROP_WEAK_OUT = """
            -- epoch 1: a scalar object dropped many times, then a WeakMap key held by its own value
            collect
            dtor s1
            dtor r1
            entries 0
            -- epoch 2: stamped, collection ends the epoch, stamped again, then a key
            collect
            dtor s2
            dtor c2
            entries 0
            -- epoch 3: a key kept alive elsewhere keeps its value; leaving the map later
            entries 1
            dtor v3
            entries 0
            dtor k3-clone
            dtor k3
            -- epoch 4: scalar objects only, drops interleaved with collections
            collect
            dtor z5
            dtor y5
            entries 0
            dtor x5
            end
            """;

    private static final String RESURRECT_PHP = """
            <?php
            #[AllowDynamicProperties]
            class R {
                public static $saved = [];
                public $n;
                function __construct($n) { $this->n = $n; }
                // PHP calls a destructor once: a resurrected object is later freed without it
                function __destruct() {
                    echo "dtor {$this->n}\\n";
                    if ($this->n === 'c') $GLOBALS['back'] = $this; else self::$saved[] = $this;
                }
            }
            class P { public $self; function __destruct() { echo "dtor p\\n"; } }
            function hold($x) { return $x; }
            function drops($o, $times) { for ($i = 0; $i < $times; $i++) { $t = $o; unset($t); hold($o); } }

            $wm = new WeakMap();
            echo "entries ", count($wm), "\\n";
            echo "-- a scalar object stamped by its drops, resurrected into a static by its destructor\\n";
            $a = new R('a');
            drops($a, 3);
            unset($a);
            $a = array_pop(R::$saved);
            echo "back {$a->n}, saved ", count(R::$saved), "\\n";
            echo "-- dropped again in the same epoch, then across collections\\n";
            drops($a, 3);
            gc_collect_cycles();
            drops($a, 2);
            gc_collect_cycles();
            drops($a, 2);
            echo "-- then a WeakMap key held by its own value, a cycle buffered after its stamp\\n";
            $p = new P(); $p->self = $p; unset($p);
            $wm[$a] = $a;
            unset($a);
            echo "collect\\n";
            gc_collect_cycles();
            echo "entries ", count($wm), "\\n";

            echo "-- a cycle whose destructor resurrects it into a global during a collection\\n";
            $c = new R('c');
            $c->self = $c;
            drops($c, 2);
            unset($c);
            gc_collect_cycles();
            echo "back ", isset($back) ? $back->n : 'none', "\\n";
            drops($back, 3);
            gc_collect_cycles();
            $wm[$back] = 'v';
            drops($back, 2);
            unset($back->self);
            echo "entries ", count($wm), "\\n";
            unset($back);
            echo "entries ", count($wm), "\\n";
            echo "end\\n";
            """;
    private static final String RESURRECT_OUT = """
            entries 0
            -- a scalar object stamped by its drops, resurrected into a static by its destructor
            dtor a
            back a, saved 0
            -- dropped again in the same epoch, then across collections
            -- then a WeakMap key held by its own value, a cycle buffered after its stamp
            collect
            dtor p
            entries 0
            -- a cycle whose destructor resurrects it into a global during a collection
            dtor c
            back c
            entries 1
            entries 0
            end
            """;

    private static final String DIM_CACHE_PHP = """
            <?php
            function show($label, $v) { echo $label, '=', var_export($v, true), "\\n"; }
            function lookups(array $a, string $tag) {
                // a hit: isset then the read of the same literal key
                show("$tag hit", isset($a['k']) ? $a['k'] : 'none');
                // a key holding null: isset is false, the read finds it (no warning)
                show("$tag null isset", isset($a['n']));
                show("$tag null read", $a['n']);
                show("$tag null coalesce", $a['n'] ?? 'dflt');
                show("$tag null ake", array_key_exists('n', $a) ? $a['n'] : 'none');
                // a missing key: isset and array_key_exists are false, the read warns
                show("$tag miss isset", isset($a['zz']));
                show("$tag miss read", $a['zz']);
                show("$tag miss ake", array_key_exists('zz', $a));
                show("$tag miss read2", $a['zz']);
                show("$tag miss quiet", $a['zz'] ?? 'dflt');
                // the empty key and same-length keys
                show("$tag empty", isset($a['']) ? $a[''] : 'none');
                show("$tag same len", isset($a['ab']) ? $a['ab'] : 'none');
                show("$tag same len2", isset($a['ba']) ? $a['ba'] : 'none');
                show("$tag same len miss", isset($a['bb']) ? $a['bb'] : 'none');
                show("$tag same len miss read", $a['bb']);
                // a numeric string key
                show("$tag numeric", isset($a['7']) ? $a['7'] : 'none');
                show("$tag numeric miss", isset($a['8']) ? $a['8'] : 'none');
            }
            // small (unindexed) and large (hashed) arrays, literal and built at run time
            $small = ['k' => 'K', 'n' => null, '' => 'E', 'ab' => 'AB', 'ba' => 'BA', 7 => 'seven'];
            lookups($small, 'small');
            $large = $small;
            for ($i = 0; $i < 20; $i++) $large["key$i"] = $i;
            lookups($large, 'large');
            $built = [];
            foreach (['k', 'n', '', 'ab', 'ba'] as $i => $name) $built[str_repeat($name, 1)] = $i === 1 ? null : strtoupper($name) . '!';
            $built[7] = 'seven!';
            lookups($built, 'built');

            function mutations() {
                $a = ['k' => 1, 'x' => 2, 'y' => 3];
                // a miss, then the key inserted: the read finds it
                show('m miss', isset($a['new']));
                $a['new'] = 'inserted';
                show('m inserted', $a['new']);
                // a hit, then the key removed: the read warns
                show('m hit', isset($a['x']));
                unset($a['x']);
                show('m removed', $a['x']);
                // removed and inserted again at another position
                show('m isset k', isset($a['k']));
                unset($a['k']);
                $a['k'] = 'again';
                show('m reinserted', $a['k']);
                // the value overwritten in place after isset
                show('m isset y', isset($a['y']));
                $a['y'] = 'over';
                show('m overwritten', $a['y']);
                // the element made a reference after isset, then changed through it
                show('m isset y2', isset($a['y']));
                $r = &$a['y'];
                $r = 'via ref';
                show('m ref read', $a['y']);
                show('m ref isset', isset($a['y']) ? $a['y'] : 'none');
                $r = null;
                show('m ref null isset', isset($a['y']));
                show('m ref null read', $a['y']);
                unset($r);
                // a copy separates: the cache of one array is not the other's
                $b = $a;
                show('m copy isset', isset($b['new']));
                $b['new'] = 'copy';
                show('m copy read', $b['new']);
                show('m orig read', $a['new']);
                // sorting reorders the entries
                $s = ['c' => 3, 'a' => 1, 'b' => 2];
                show('m sort isset', isset($s['c']));
                ksort($s);
                show('m sort read', $s['c']);
                show('m sort keys', array_keys($s));
                // array_shift renumbers and moves
                $q = ['p' => 'P', 'q' => 'Q'];
                show('m shift isset', isset($q['q']));
                array_shift($q);
                show('m shift read', $q['q']);
                // emptied and refilled
                $e = ['k' => 'old'];
                show('m e isset', isset($e['k']));
                $e = [];
                show('m e read', $e['k'] ?? 'gone');
                $e['k'] = 'new';
                show('m e refilled', $e['k']);
                // a large array: removal, reinsert, then lookups past the first probe
                $l = [];
                for ($i = 0; $i < 40; $i++) $l["k$i"] = $i;
                show('m l isset', isset($l['k5']));
                unset($l['k5']);
                show('m l removed', $l['k5'] ?? 'gone');
                $l['k5'] = 'back';
                show('m l back', isset($l['k5']) ? $l['k5'] : 'none');
                $sum = 0;
                for ($i = 0; $i < 40; $i++) { $key = "k$i"; if (isset($l[$key])) $sum += is_int($l[$key]) ? $l[$key] : 100; }
                show('m l sum', $sum);
            }
            mutations();

            // keys equal to a literal but built at run time (another instance) in a hashed array
            function nonIdentity() {
                $a = [];
                for ($i = 0; $i < 12; $i++) $a[implode('', ['ke', 'y', (string) $i])] = "v$i";
                $a[implode('', ['ali', 'ce'])] = 'A';
                show('ni key3', $a['key3']);
                show('ni alice', isset($a['alice']) ? $a['alice'] : 'none');
                show('ni ake', array_key_exists('key11', $a) ? $a['key11'] : 'none');
                show('ni miss', $a['bob'] ?? 'none');
            }
            nonIdentity();

            // keys built by appending (a shared append buffer) in a small array, found by same-length literals
            function tailKeys() {
                $a = [];
                foreach (['ab', 'ac', 'bc', ''] as $part) { $key = 'x'; $key .= $part; $key .= 'z'; $a[$key] = strtoupper($key); }
                show('tk xabz', $a['xabz']);
                show('tk xacz', isset($a['xacz']) ? $a['xacz'] : 'none');
                show('tk xbcz', array_key_exists('xbcz', $a) ? $a['xbcz'] : 'none');
                show('tk xz', $a['xz']);
                show('tk xbbz', $a['xbbz'] ?? 'none');
                show('tk yabz', $a['yabz'] ?? 'none');
                show('tk count', count($a));
            }
            tailKeys();
            """;
    private static final String DIM_CACHE_OUT = """
            small hit='K'
            small null isset=false
            small null read=NULL
            small null coalesce='dflt'
            small null ake=NULL
            small miss isset=false

            Warning: Undefined array key "zz" in FILE on line 13
            small miss read=NULL
            small miss ake=false

            Warning: Undefined array key "zz" in FILE on line 15
            small miss read2=NULL
            small miss quiet='dflt'
            small empty='E'
            small same len='AB'
            small same len2='BA'
            small same len miss='none'

            Warning: Undefined array key "bb" in FILE on line 22
            small same len miss read=NULL
            small numeric='seven'
            small numeric miss='none'
            large hit='K'
            large null isset=false
            large null read=NULL
            large null coalesce='dflt'
            large null ake=NULL
            large miss isset=false

            Warning: Undefined array key "zz" in FILE on line 13
            large miss read=NULL
            large miss ake=false

            Warning: Undefined array key "zz" in FILE on line 15
            large miss read2=NULL
            large miss quiet='dflt'
            large empty='E'
            large same len='AB'
            large same len2='BA'
            large same len miss='none'

            Warning: Undefined array key "bb" in FILE on line 22
            large same len miss read=NULL
            large numeric='seven'
            large numeric miss='none'
            built hit='K!'
            built null isset=false
            built null read=NULL
            built null coalesce='dflt'
            built null ake=NULL
            built miss isset=false

            Warning: Undefined array key "zz" in FILE on line 13
            built miss read=NULL
            built miss ake=false

            Warning: Undefined array key "zz" in FILE on line 15
            built miss read2=NULL
            built miss quiet='dflt'
            built empty='!'
            built same len='AB!'
            built same len2='BA!'
            built same len miss='none'

            Warning: Undefined array key "bb" in FILE on line 22
            built same len miss read=NULL
            built numeric='seven!'
            built numeric miss='none'
            m miss=false
            m inserted='inserted'
            m hit=true

            Warning: Undefined array key "x" in FILE on line 47
            m removed=NULL
            m isset k=true
            m reinserted='again'
            m isset y=true
            m overwritten='over'
            m isset y2=true
            m ref read='via ref'
            m ref isset='via ref'
            m ref null isset=false
            m ref null read=NULL
            m copy isset=true
            m copy read='copy'
            m orig read='inserted'
            m sort isset=true
            m sort read=3
            m sort keys=array (
              0 => 'a',
              1 => 'b',
              2 => 'c',
            )
            m shift isset=true
            m shift read='Q'
            m e isset=true
            m e read='gone'
            m e refilled='new'
            m l isset=true
            m l removed='gone'
            m l back='back'
            m l sum=875
            ni key3='v3'
            ni alice='A'
            ni ake='v11'
            ni miss='none'
            tk xabz='XABZ'
            tk xacz='XACZ'
            tk xbcz='XBCZ'
            tk xz='XZ'
            tk xbbz='none'
            tk yabz='none'
            tk count=4
            """;

    private static final String NS_CALLS_PHP = """
            <?php
            namespace Ns;
            class D {
                function __construct(public $n) {}
                function __destruct() { echo "dtor {$this->n}\\n"; }
            }
            // a user function named like a builtin: unqualified calls in this namespace reach it, \\strlen the builtin
            function strlen($x) { return new D($x); }
            function calls($p) {
                $g = \\strlen($p);
                $t = \\is_array($p);
                $s = \\sprintf('<%s>', $p);
                $u = strlen($p);
                $u = 0;
                echo "after u\\n";
                $q = \\Ns\\strlen("q$p");
                $q = 0;
                echo "after q\\n";
                return "$g " . ($t ? 'true' : 'false') . " $s";
            }
            class H { public $d; }
            // (int), (float), (string) and (bool) make scalars; (array) and (object) make counted values that own what they hold
            function casts($p) {
                $i = (int) $p; $f = (float) $p; $s = (string) $p; $b = (bool) $p;
                $h = new H; $h->d = new D("array $p");
                $a = (array) $h; $h = null;
                $o = (object) ['d' => new D("object $p")];
                $a = null;
                echo "after array\\n";
                $o = null;
                echo "after object\\n";
                return var_export([$i, $f, $s, $b], true);
            }
            echo calls('abc'), "\\n";
            echo casts('12.5'), "\\n";
            echo casts('0'), "\\n";
            echo "end\\n";
            """;
    private static final String NS_CALLS_OUT = """
            dtor abc
            after u
            dtor qabc
            after q
            3 false <abc>
            dtor array 12.5
            after array
            dtor object 12.5
            after object
            array (
              0 => 12,
              1 => 12.5,
              2 => '12.5',
              3 => true,
            )
            dtor array 0
            after array
            dtor object 0
            after object
            array (
              0 => 0,
              1 => 0.0,
              2 => '0',
              3 => false,
            )
            end
            """;

    private static final String EACH_KEYS_PHP = """
            <?php
            class K {
                public $n;
                function __construct($n) { $this->n = $n; }
                function __destruct() { echo "dtor K{$this->n}\\n"; }
                function __toString(): string { return "K{$this->n}"; }
            }
            class ObjectKeys implements Iterator {
                private $i = 0;
                function current(): mixed { return $this->i * 10; }
                function key(): mixed { return new K($this->i); }
                function next(): void { $this->i++; }
                function rewind(): void { $this->i = 0; }
                function valid(): bool { return $this->i < 3; }
            }
            class Agg implements IteratorAggregate {
                function getIterator(): Iterator { return new ObjectKeys(); }
            }
            function gen() { yield new K('g1') => 'a'; yield new K('g2') => 'b'; }

            // a proven array: the key holds ints and strings only
            function arrayKeys(array $a) {
                $s = '';
                foreach ($a as $k => $v) { $s .= $k . '=' . $v . ','; }
                echo "last key ", var_export($k, true), "\\n";
                return $s;
            }
            function literalKeys() {
                $s = '';
                foreach (['x' => 1, 5 => 2, 'y' => 3] as $k => $v) $s .= "$k:$v,";
                return $s;
            }
            function builtinKeys(array $a) {
                $s = '';
                foreach (array_keys($a) as $k => $v) $s .= "$k:$v,";
                return $s;
            }
            // an iterator whose key() is a new object with a destructor: each key is released when the next one replaces it
            function iteratorKeys($it) {
                foreach ($it as $k => $v) { echo "key $k val $v\\n"; }
                echo "after loop, key $k\\n";
            }
            // the same CV bound over an array and over an iterator
            function mixedSources(array $a, $it) {
                foreach ($a as $k => $v) { echo "array key $k\\n"; }
                foreach ($it as $k => $v) { echo "iter key $k\\n"; }
                echo "mixed end $k\\n";
            }
            // a proven array's key overwritten with an object
            function keyOverwritten(array $a) {
                foreach ($a as $k => $v) { echo "key $k\\n"; }
                $k = new K('over');
                echo "overwritten $k\\n";
                $k = 1;
                echo "back to int\\n";
            }
            // by reference over an array, then keys over an ArrayObject
            function byRef(array $a) {
                foreach ($a as $k => &$v) { $v = "$k!"; }
                unset($v);
                echo implode(',', $a), " last $k\\n";
                foreach (new ArrayObject(['p' => 1, 'q' => 2]) as $k => $v) echo "ao $k $v\\n";
            }
            function keyAsArrayKey(array $a) {
                $out = [];
                foreach ($a as $k => $v) { $out[$k] = $v; $copy = $k; }
                echo "copy $copy count ", count($out), "\\n";
                return $out;
            }

            // the key CV is also a catch variable, or also bound as another foreach's value
            function keyAndCatch(array $a) {
                foreach ($a as $e => $v) echo "key $e\\n";
                try { throw new RuntimeException('boom'); } catch (RuntimeException $e) { echo "caught ", $e->getMessage(), "\\n"; }
                echo "after catch ", $e->getMessage(), "\\n";
            }
            function keyAndValue(array $a) {
                foreach ($a as $k => $v) echo "key $k\\n";
                foreach ([new K('val')] as $k) echo "value $k\\n";
                echo "end $k\\n";
            }

            echo arrayKeys(['a' => 1, 2 => 'two', 'c' => 3]), "\\n";
            echo literalKeys(), "\\n";
            echo builtinKeys(['u' => 1, 'v' => 2]), "\\n";
            iteratorKeys(new ObjectKeys());
            echo "-- aggregate\\n";
            iteratorKeys(new Agg());
            echo "-- generator\\n";
            iteratorKeys(gen());
            echo "-- mixed\\n";
            mixedSources([1, 2], new ObjectKeys());
            echo "-- overwritten\\n";
            keyOverwritten(['a' => 1]);
            echo "-- by ref\\n";
            byRef(['m' => 1, 'n' => 2]);
            echo "-- as key\\n";
            var_dump(keyAsArrayKey(['s' => 1, 9 => 2]));
            echo "-- catch\\n";
            keyAndCatch([1]);
            echo "-- value\\n";
            keyAndValue(['z' => 1]);
            echo "end\\n";
            """;
    private static final String EACH_KEYS_OUT = """
            last key 'c'
            a=1,2=two,c=3,
            x:1,5:2,y:3,
            0:u,1:v,
            key K0 val 0
            dtor K0
            key K1 val 10
            dtor K1
            key K2 val 20
            after loop, key K2
            dtor K2
            -- aggregate
            key K0 val 0
            dtor K0
            key K1 val 10
            dtor K1
            key K2 val 20
            after loop, key K2
            dtor K2
            -- generator
            key Kg1 val a
            dtor Kg1
            key Kg2 val b
            after loop, key Kg2
            dtor Kg2
            -- mixed
            array key 0
            array key 1
            iter key K0
            dtor K0
            iter key K1
            dtor K1
            iter key K2
            mixed end K2
            dtor K2
            -- overwritten
            key a
            overwritten Kover
            dtor Kover
            back to int
            -- by ref
            m!,n! last n
            ao p 1
            ao q 2
            -- as key
            copy 9 count 2
            array(2) {
              ["s"]=>
              int(1)
              [9]=>
              int(2)
            }
            -- catch
            key 0
            caught boom
            after catch boom
            -- value
            key z
            value Kval
            end Kval
            dtor Kval
            end
            """;

    private static final String SAME_CV_PHP = """
            <?php
            class D {
                public $n;
                function __construct($n) { $this->n = $n; }
                function __destruct() { echo "dtor {$this->n}\\n"; }
            }
            // one CV as the key and the value of a foreach over a proven array of objects: the value is bound first, then the
            // key replaces it, so the CV holds an object between the two
            function same_cv(array $a) {
                foreach ($a as $x => $x) { echo "x=", $x instanceof D ? "object {$x->n}" : $x, "\\n"; }
                echo "after loop x=", $x instanceof D ? "object {$x->n}" : $x, "\\n";
            }
            // a key CV of a proven array also assigned an object: it holds the last value after the loop
            function value_then_key(array $a) {
                foreach ($a as $x => $v) { $x = $v; }
                unset($v);
                echo "after loop x={$x->n}\\n";
                $x = 0;
                echo "x reset\\n";
            }
            same_cv([new D('a'), new D('b')]);
            echo "returned\\n";
            same_cv(['k' => new D('c')]);
            echo "returned\\n";
            $held = ['p' => new D('d'), 'q' => new D('e')];
            value_then_key($held);
            echo "returned\\n";
            $held = null;
            echo "end\\n";
            """;
    private static final String SAME_CV_OUT = """
            x=0
            x=1
            after loop x=1
            dtor a
            dtor b
            returned
            x=k
            after loop x=k
            dtor c
            returned
            after loop x=e
            x reset
            returned
            dtor d
            dtor e
            end
            """;

    private static final String DYN_SCOPE_PHP = """
            <?php
            class K {
                public $n;
                function __construct($n) { $this->n = $n; }
                function __destruct() { echo "dtor K{$this->n}\\n"; }
                function __toString(): string { return "K{$this->n}"; }
            }
            class ObjectKeys implements Iterator {
                private $i = 0;
                function current(): mixed { return $this->i * 10; }
                function key(): mixed { return new K($this->i); }
                function next(): void { $this->i++; }
                function rewind(): void { $this->i = 0; }
                function valid(): bool { return $this->i < 3; }
            }
            // an array parameter rebound through the dynamic scope: the loop iterates an Iterator with object keys
            function by_variable_variable(array $a, string $name) {
                $$name = new ObjectKeys();
                foreach ($a as $k => $v) { echo "key $k val $v\\n"; }
                echo "after loop, key $k\\n";
            }
            function by_extract(array $a) {
                extract(['a' => new ObjectKeys()]);
                foreach ($a as $k => $v) { echo "key $k val $v\\n"; }
                echo "after loop, key $k\\n";
            }
            by_variable_variable([1, 2], 'a');
            echo "-- extract\\n";
            by_extract([1, 2]);
            echo "end\\n";
            """;
    private static final String DYN_SCOPE_OUT = """
            key K0 val 0
            dtor K0
            key K1 val 10
            dtor K1
            key K2 val 20
            after loop, key K2
            dtor K2
            -- extract
            key K0 val 0
            dtor K0
            key K1 val 10
            dtor K1
            key K2 val 20
            after loop, key K2
            dtor K2
            end
            """;
}
