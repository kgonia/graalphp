package pl.codeloom.php.b1.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

/** The public embedding API: PhpEngine, PhpContext, PhpResult and PhpContextSnapshot over B1. */
class PhpEngineTest {
    @Test void evalRunsSourceTextAsAFile() {
        try (PhpEngine engine = PhpEngine.builder().build(); PhpContext php = engine.newContext()) {
            PhpResult result = php.eval("before <?php echo strtoupper('hello'), ' ', __FILE__, ' ', PHP_SAPI;");
            assertEquals("before HELLO Standard input code cli", result.stdout());
            assertEquals(0, result.exitStatus());
            assertTrue(result.succeeded());
            assertEquals("", result.stderr());
            assertFalse(result.timedOut());
            assertArrayEquals(result.stdout().getBytes(StandardCharsets.UTF_8), result.stdoutBytes());
            assertEquals("/app/x.php", php.eval("/app/x.php", "<?php echo __FILE__;").stdout());
        }
    }

    @Test void runFileResolvesAgainstTheDocrootLikePhpCli(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("hello.php"), "<?php echo 'hi from ', basename(__FILE__), \"\\n\"; $seen = 1;");
        try (PhpEngine engine = PhpEngine.builder().docroot(dir).build(); PhpContext php = engine.newContext()) {
            assertEquals("hi from hello.php\n", php.runFile(Path.of("hello.php")).stdout());
            assertEquals("1", php.eval("<?php echo $seen;").stdout(), "a file runs at the top level of the request");
            PhpResult missing = php.runFile(Path.of("missing.php"));
            assertEquals(1, missing.exitStatus());
            assertEquals("Could not open input file: missing.php\n", missing.stdout());
            assertFalse(php.isEnded(), "nothing ran");
        }
    }

    @Test void callsContinueOneRequestAndFlushTheirBuffers() {
        try (PhpEngine engine = PhpEngine.builder().build(); PhpContext php = engine.newContext()) {
            assertEquals("buffered", php.eval("<?php $x = 41; function plusOne($v) { return $v + 1; } ob_start(); echo 'buffered';")
                    .stdout(), "an open output buffer is flushed at the call's end");
            assertEquals("42", php.eval("<?php echo plusOne($x);").stdout());
            assertEquals("0", php.eval("<?php echo ob_get_level();").stdout());
        }
    }

    @Test void uncaughtExceptionsAndExitEndTheRequestUntilRestored() {
        try (PhpEngine engine = PhpEngine.builder().build(); PhpContext php = engine.newContext()) {
            PhpContextSnapshot clean = php.snapshot();
            PhpResult uncaught = php.eval("<?php echo 'a'; throw new RuntimeException('boom');");
            assertEquals(255, uncaught.exitStatus());
            assertTrue(uncaught.stdout().startsWith("a") && uncaught.stdout().contains("Uncaught RuntimeException: boom in Standard input code:1"),
                    uncaught.stdout() + " / " + uncaught.stderr());
            assertTrue(php.isEnded());
            assertThrows(IllegalStateException.class, () -> php.eval("<?php echo 'refused';"));
            assertThrows(IllegalStateException.class, php::snapshot);
            php.restoreFrom(clean);
            assertFalse(php.isEnded());

            PhpResult caught = php.eval("<?php try { throw new LogicException('x'); } catch (LogicException $e) { echo 'caught ', $e->getMessage(); }");
            assertEquals("caught x", caught.stdout());
            assertEquals(0, caught.exitStatus());

            PhpResult exited = php.eval("<?php echo 'bye'; exit(3);");
            assertEquals(3, exited.exitStatus());
            assertEquals("bye", exited.stdout());
            assertTrue(php.isEnded());
            php.restoreFrom(clean);

            PhpResult parse = php.eval("<?php echo 1 +;");
            assertEquals(255, parse.exitStatus());
            assertTrue(parse.stdout().contains("Parse error: syntax error"), parse.stdout());
            php.restoreFrom(clean);
            assertEquals("ok", php.eval("<?php echo 'ok';").stdout());
        }
    }

    @Test void snapshotsAreIsolatedAcrossContextsAndRestores() {
        try (PhpEngine engine = PhpEngine.builder().build(); PhpContext boot = engine.newContext();
             PhpContext a = engine.newContext(); PhpContext b = engine.newContext()) {
            boot.eval("<?php $config = ['debug' => true, 'name' => 'seed']; define('SEEDED', 1); ini_set('memory_limit', '200M');");
            PhpContextSnapshot image = boot.snapshot();
            String report = "<?php echo json_encode($config), ' ', defined('SEEDED') ? 'const' : 'none', ' ', ini_get('memory_limit'), ' ', isset($added) ? 'added' : 'clean', ';';";
            String fresh = "{\"debug\":true,\"name\":\"seed\"} const 200M clean;";
            a.restoreFrom(image);
            b.restoreFrom(image);
            a.eval("<?php $config['name'] = 'a'; $added = 1; ini_set('memory_limit', '300M');");
            assertEquals("{\"debug\":true,\"name\":\"a\"} const 300M added;", a.eval(report).stdout());
            assertEquals(fresh, b.eval(report).stdout(), "b never sees a's writes");
            a.restoreFrom(image);
            assertEquals(fresh, a.eval(report).stdout(), "a restored starts from the image again");

            a.eval("<?php $object = new stdClass;");
            assertThrows(IllegalArgumentException.class, a::snapshot, "objects are not pure data");
            try (PhpEngine other = PhpEngine.builder().build(); PhpContext stranger = other.newContext()) {
                assertThrows(IllegalArgumentException.class, () -> stranger.restoreFrom(image));
            }
        }
    }

    @Test void restoreAndShutdownReturnWhatEndingTheRequestWrote() {
        try (PhpEngine engine = PhpEngine.builder().build()) {
            PhpContext php = engine.newContext();
            PhpContextSnapshot clean = php.snapshot();
            php.eval("<?php class Bye { function __destruct() { echo 'destructed '; } } $bye = new Bye; register_shutdown_function(function () { echo 'shutdown '; });");
            assertEquals("shutdown destructed ", php.restoreFrom(clean).stdout());
            php.eval("<?php class Bye2 { public $self; function __destruct() { echo 'cycle '; } } $c = new Bye2; $c->self = $c; unset($c); $kept = new Bye2;");
            PhpResult end = php.shutdown();
            assertTrue(end.stdout().contains("cycle cycle "), end.stdout());
            assertTrue(php.isClosed());
            assertEquals(0, php.liveDestructibles());
            assertEquals(0, php.gcRoots());
            assertEquals(0, php.openPdoConnections());
            assertThrows(IllegalStateException.class, () -> php.eval("<?php echo 1;"));
            php.close();
        }
    }

    @Test void contextsShareTheEnginesCompiledCode(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("lib.php"), "<?php function twice($v) { return 2 * $v; } echo twice(21);");
        try (PhpEngine engine = PhpEngine.builder().docroot(dir).validateTimestamps(false).build()) {
            for (int i = 0; i < 3; i++) {
                try (PhpContext php = engine.newContext()) {
                    assertEquals("42", php.runFile(Path.of("lib.php")).stdout());
                    assertEquals("42", php.eval("<?php echo twice(21);").stdout());
                }
            }
            PhpEngine.CacheStats stats = engine.cacheStats();
            assertEquals(1, stats.fileReads(), stats.toString());
            assertEquals(2, stats.linkedUnits(), "one file and one source text: " + stats);
            assertTrue(stats.hits() >= 4, stats.toString());
        }
    }

    @Test void concurrentContextsRunIsolatedOnTheEnginesSupervisor() throws Exception {
        try (PhpEngine engine = PhpEngine.builder().maxWorkers(4).build()) {
            List<Callable<PhpResult>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                int n = i;
                tasks.add(() -> {
                    try (PhpContext php = engine.newContext()) {
                        php.eval("<?php $mine = [];");
                        php.eval("<?php $mine[] = " + n + "; $mine[] = " + n + " * 2;");
                        PhpResult result = php.eval("<?php echo array_sum($mine);");
                        assertEquals(0, php.liveDestructibles());
                        return result;
                    }
                });
            }
            List<PhpResult> results = engine.runConcurrent(tasks, Duration.ofMinutes(2));
            for (int i = 0; i < 12; i++) assertEquals(String.valueOf(3 * i), results.get(i).stdout());
            assertEquals("done", engine.executeWithTimeout(Duration.ofSeconds(30), () -> "done"));
            assertThrows(TimeoutException.class, () -> engine.executeWithTimeout(Duration.ofMillis(50), () -> {
                Thread.sleep(30_000);
                return "never";
            }));
        }
    }

    @Test void theRequestTimeoutStopsWaitingAndRetiresTheContext() {
        try (PhpEngine engine = PhpEngine.builder().requestTimeout(Duration.ofMillis(150)).build()) {
            PhpContext php = engine.newContext();
            assertEquals("quick", php.eval("<?php echo 'quick';").stdout());
            PhpResult slow = php.eval("<?php $until = microtime(true) + 0.6; while (microtime(true) < $until) { } echo 'late';");
            assertTrue(slow.timedOut());
            assertEquals(255, slow.exitStatus());
            assertFalse(slow.succeeded());
            assertTrue(slow.elapsed().toMillis() >= 550, "returned once the code ended: " + slow.elapsed());
            assertTrue(php.isBroken());
            assertThrows(IllegalStateException.class, () -> php.eval("<?php echo 1;"));
            php.close();
            assertEquals(0, php.liveDestructibles());
            assertEquals(0, php.gcRoots());
        }
    }

    @Test void closingTheEngineClosesItsContextsAndDropsItsCode() {
        PhpEngine engine = PhpEngine.builder().build();
        PhpContext php = engine.newContext();
        assertEquals("3", php.eval("<?php function add($a, $b) { return $a + $b; } echo add(1, 2);").stdout());
        WeakReference<Object> cache = new WeakReference<>(engine.codeCache());
        assertNotNull(cache.get());
        engine.close();
        assertTrue(php.isClosed());
        assertTrue(engine.isClosed());
        assertThrows(IllegalStateException.class, engine::newContext);
        engine.close();
        for (int i = 0; i < 50 && cache.get() != null; i++) {
            System.gc();
            try { Thread.sleep(20); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }
        assertNull(cache.get(), "the code cache (and its hidden classes) can be unloaded");
    }

    @Test void builderRejectsBadSettings(@TempDir Path dir) throws Exception {
        assertThrows(IllegalArgumentException.class, () -> PhpEngine.builder().budget(0));
        assertThrows(IllegalArgumentException.class, () -> PhpEngine.builder().maxWorkers(0));
        assertThrows(IllegalArgumentException.class, () -> PhpEngine.builder().requestTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> PhpEngine.builder().docroot(dir.resolve("missing")));
        Path file = Files.writeString(dir.resolve("file.txt"), "x");
        assertThrows(IllegalArgumentException.class, () -> PhpEngine.builder().docroot(file));
        try (PhpEngine engine = PhpEngine.builder().docroot(dir).budget(220).ini("memory_limit", "64M").build();
             PhpContext php = engine.newContext()) {
            assertEquals(220, engine.budget());
            assertEquals(dir.toRealPath(), engine.docroot());
            assertNull(engine.requestTimeout());
            assertEquals("64M", php.eval("<?php echo ini_get('memory_limit');").stdout());
        }
    }

    /** The public API names neither Truffle, GraalVM nor B1's runtime (B1RequestContext and friends). */
    @Test void publicSignaturesExposeNoRuntimeTypes() {
        for (Class<?> type : List.of(PhpEngine.class, PhpEngine.Builder.class, PhpEngine.CacheStats.class, PhpContext.class,
                PhpResult.class, PhpContextSnapshot.class)) {
            List<Type> exposed = new ArrayList<>();
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) continue;
                exposed.add(method.getGenericReturnType());
                exposed.addAll(List.of(method.getGenericParameterTypes()));
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (Modifier.isPublic(constructor.getModifiers())) exposed.addAll(List.of(constructor.getGenericParameterTypes()));
            }
            for (Type t : exposed) {
                String name = t.getTypeName();
                assertFalse(name.contains("pl.codeloom.php.b1.runtime") || name.contains("com.oracle.truffle")
                        || name.contains("org.graalvm") || name.contains("B1CodeCache"), type.getSimpleName() + " exposes " + name);
            }
        }
    }
}
