package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.b1.runtime.B1Array;
import pl.codeloom.php.b1.runtime.B1BootstrapSnapshot;
import pl.codeloom.php.b1.runtime.B1Bytes;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * exp019: the per-context tables indexed by compact call-site ids (global constants, literal class constants,
 * literal static calls, literal instanceof and declared types) and the cached ClassDef.nameBytes behind ::class and
 * get_class(). Every script under {@code b1/exp019} has its PHP 8.5.13 CLI output beside it ({@code NAME.stdout},
 * paths cut to the file name; resume.stdout is boot.php then resume.php in one PHP run). Each mode must reproduce it
 * byte for byte and leave no GC roots or live destructibles: a context of its own, b1.slow, a shared code cache cold
 * and warm, one worker context over several requests (restoreFrom), --mode=freeze (restoreBootstrap) and workers on
 * one registry at once.
 */
class Exp019SymbolSiteTablesTest {
    private static final Path RESOURCES = Path.of("src/test/resources/b1/exp019");
    /** Every script that runs alone (boot.php and resume.php run as the freeze pair). */
    private static final List<String> SCRIPTS = List.of("consts", "class_consts", "class_names", "static_calls", "types",
            "types_strict", "implicit", "aliases", "sid", "sid_defined", "request_a", "request_b");

    @TempDir Path work;

    /** The scripts copied where they run (the sid scripts keep their session files beside them). */
    private Path script(String name) throws IOException {
        Path file = work.resolve(name + ".php");
        if (!Files.exists(file)) Files.copy(RESOURCES.resolve(name + ".php"), file);
        return file;
    }

    private static String expected(String name) throws IOException {
        return Files.readString(RESOURCES.resolve(name + ".stdout"), StandardCharsets.UTF_8);
    }

    /** Diagnostics name the script by its path: cut to the file name, as the oracle files are. */
    private static String normalized(ByteArrayOutputStream out) {
        return out.toString(StandardCharsets.UTF_8).replaceAll("[^\\s'\"(]*[\\\\/]([A-Za-z0-9_]+\\.php)", "$1");
    }

    private static String runPhp(Path file, B1CodeCache cache, boolean slow) {
        if (slow) System.setProperty("b1.slow", "true");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            if (cache != null) ctx.shareCode(cache);
            B1Object.release(ctx, B1Compiler.runScript(ctx, file, 7500));
            ctx.shutdown();
            assertEquals(0, ctx.exitStatus(), "exit status");
            assertEquals(0, ctx.liveDestructibleCount(), "live destructibles");
            assertEquals(0, ctx.gcRootCount(), "gc roots");
            return normalized(out);
        } finally {
            if (slow) System.clearProperty("b1.slow");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"consts", "class_consts", "class_names", "static_calls", "types", "types_strict", "implicit",
            "aliases", "sid", "sid_defined", "request_a", "request_b"})
    void matchesPhpAloneSlowAndOnASharedCodeCache(String name) throws IOException {
        Path file = script(name);
        String expected = expected(name);
        assertEquals(expected, runPhp(file, null, false), name + ": own context");
        assertEquals(expected, runPhp(file, null, true), name + ": b1.slow");
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runPhp(file, cache, false), name + ": shared code, cold");
        assertEquals(expected, runPhp(file, cache, false), name + ": shared code, warm");
    }

    /**
     * One worker context, php-fpm style: restoreFrom before each request. request_a and request_b declare the same
     * names differently (RQ, Shape::KIND, Shape::make(), instanceof Shape, the enum Mood), sid.php defines SID only
     * once its session starts and sid_defined.php defines it before the session replaces its value: a slot one
     * request filled must not answer the next.
     */
    @Test void restoreFromDropsEveryRequestsSites() throws IOException {
        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Snapshot clean = ctx.freezePureData();
        Map<String, Path> files = new HashMap<>();
        for (String name : SCRIPTS) files.put(name, script(name));
        // aliases.php, types.php and types_strict.php run once each: a class_alias outlives restoreFrom (HEAD does
        // the same; reported, not exp019's)
        List<String> order = List.of("request_a", "request_b", "request_a", "sid", "consts", "sid_defined", "sid",
                "request_b", "class_consts", "static_calls", "request_a", "types", "types_strict", "aliases", "class_names",
                "request_b", "static_calls", "implicit", "request_a", "consts", "implicit", "class_consts");
        for (int i = 0; i < order.size(); i++) {
            String name = order.get(i);
            Path file = files.get(name);
            out.reset();
            ctx.restoreFrom(clean);
            ctx.beginCliRequest();
            Object result = ctx.runRequest(() -> B1Compiler.runScript(ctx, file, 7500));
            try { B1Object.release(ctx, result); }
            finally { ctx.finishRequest(); }
            assertEquals(expected(name), normalized(out), "request " + i + ": " + name);
            assertEquals(0, ctx.liveDestructibleCount(), "request " + i + ": " + name);
            assertEquals(0, ctx.gcRootCount(), "request " + i + ": " + name);
        }
        ctx.shutdown();
    }

    /**
     * --mode=freeze: requests restore a bootstrap that declared constants, classes, an enum and objects. Each request
     * reads them through its own slots, defines its own (REQ_C, ReqCls, then request_a's and request_b's names), and
     * the next restore drops them.
     */
    @Test void restoreBootstrapRequestsLinkTheBootstrapAndDropTheirOwn() throws IOException {
        B1CodeCache cache = new B1CodeCache();
        Path boot = script("boot"), resume = script("resume");
        ByteArrayOutputStream bootOut = new ByteArrayOutputStream();
        B1RequestContext bootCtx = new B1RequestContext(bootOut);
        bootCtx.shareCode(cache);
        bootCtx.beginCliRequest();
        B1Object.release(bootCtx, bootCtx.runRequest(() -> B1Compiler.runScript(bootCtx, boot, 7500)));
        assertEquals("", bootOut.toString(StandardCharsets.UTF_8));
        B1BootstrapSnapshot snapshot = bootCtx.freezeBootstrap();
        bootCtx.shutdown();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        Map<String, Path> files = Map.of("resume", resume, "request_a", script("request_a"), "request_b", script("request_b"));
        List<String> order = List.of("resume", "resume", "request_a", "resume", "request_b", "request_a", "resume");
        for (int i = 0; i < order.size(); i++) {
            String name = order.get(i);
            Path file = files.get(name);
            out.reset();
            ctx.restoreBootstrap(snapshot);
            ctx.beginCliRequest();
            Object result = ctx.runRequest(() -> B1Compiler.runScript(ctx, file, 7500));
            try { B1Object.release(ctx, result); }
            finally { ctx.finishRequest(); }
            assertEquals(expected(name), normalized(out), "freeze request " + i + ": " + name);
            assertEquals(0, ctx.liveDestructibleCount(), "freeze request " + i + ": " + name);
            assertEquals(0, ctx.gcRootCount(), "freeze request " + i + ": " + name);
        }
        ctx.shutdown();
    }

    /** Workers on one code cache allocate ids in one registry at once, each linking its own slots. */
    @Test void workersOnOneRegistryEachLinkTheirOwnSites() throws Exception {
        List<String> names = SCRIPTS.stream().filter(n -> !n.startsWith("sid")).toList();
        Map<String, Path> files = new HashMap<>();
        Map<String, String> expected = new HashMap<>();
        for (String name : names) { files.put(name, script(name)); expected.put(name, expected(name)); }
        int workers = 4, rounds = 3;
        B1CodeCache shared = new B1CodeCache();
        CyclicBarrier barrier = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                int first = w;
                futures.add(pool.submit(() -> {
                    barrier.await();
                    List<String> failures = new ArrayList<>();
                    for (int r = 0; r < rounds; r++) {
                        for (int k = 0; k < names.size(); k++) {
                            String name = names.get((first + k) % names.size());
                            String actual = runPhp(files.get(name), shared, false);
                            if (!actual.equals(expected.get(name))) failures.add("round " + r + " " + name + ":\n" + actual);
                        }
                    }
                    return failures;
                }));
            }
            for (int w = 0; w < workers; w++) assertEquals(List.of(), futures.get(w).get(), "worker " + w);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Each kind of call-site key is numbered densely from 0 on its own, and every id reads its key back. */
    @Test void registryNumbersEachKindOfKeyDensely() {
        B1Symbols symbols = new B1Symbols();
        int foo = symbols.of("foo");
        assertEquals(0, symbols.ofConstant("FOO", null));
        assertEquals(1, symbols.ofConstant("NS\\FOO", "FOO"));
        assertEquals(2, symbols.ofConstant("NS\\FOO", null), "a qualified read is another key than the fallback one");
        assertEquals(1, symbols.ofConstant("NS\\FOO", "FOO"));
        assertEquals(0, symbols.ofClassConstant("A", "X"));
        assertEquals(1, symbols.ofClassConstant("A", "x"), "class constant names are case-sensitive");
        assertEquals(0, symbols.ofStaticMethod("A", "make", "make"));
        assertEquals(1, symbols.ofStaticMethod("a", "make", "make"), "the class as written is part of the key");
        assertEquals(0, symbols.ofType("?Foo"));
        assertEquals(1, symbols.ofType("int|string"));
        assertEquals(foo, symbols.of("foo"));
        assertEquals("foo", symbols.name(foo));
        assertEquals(new B1Symbols.ConstantKey("NS\\FOO", "FOO"), symbols.constant(1));
        assertEquals(new B1Symbols.ClassConstantKey("A", "x"), symbols.classConstant(1));
        assertEquals(new B1Symbols.StaticMethodKey("a", "make", "make"), symbols.staticMethod(1));
        assertEquals("int|string", symbols.type(1));
        for (int i = 0; i < 300; i++) assertEquals(i + 2, symbols.ofType("T" + i));
        assertEquals("T299", symbols.type(301));
        assertNotEquals(symbols.of("bar"), foo);
    }

    /**
     * The hot entry points stay within C2's MaxInlineSize (35 B), their miss paths out of line, and the brief's
     * guardrails on B1Array.release and B1Bytes.sealed hold.
     */
    @Test void hotEntryPointsFitTheInliningLimit() throws IOException {
        Map<String, Integer> context = codeLengths(B1RequestContext.class);
        for (String method : List.of("constantAt", "classConstantAt", "staticMethodAt", "instanceOfAt", "instanceOfLink",
                "parsedTypeAt", "prepareStatic"))
            assertTrue(context.get(method) <= 35, method + " " + context.get(method) + " B");
        int admits = codeLengths(B1RequestContext.ClassDef.class).get("admits");
        assertTrue(admits <= 35, "ClassDef.admits " + admits + " B");
        int release = codeLengths(B1Array.class).get("release(Lpl/codeloom/php/b1/runtime/B1RequestContext;)V");
        assertTrue(release <= 35, "B1Array.release " + release + " B");
        int sealed = codeLengths(B1Bytes.class).get("sealed()Lpl/codeloom/php/b1/runtime/B1Bytes;");
        assertTrue(sealed <= 35, "B1Bytes.sealed " + sealed + " B");
    }

    /** Code length by method name, and by name and descriptor. */
    private static Map<String, Integer> codeLengths(Class<?> type) throws IOException {
        byte[] bytes;
        try (InputStream in = type.getClassLoader().getResourceAsStream(type.getName().replace('.', '/') + ".class")) {
            bytes = in.readAllBytes();
        }
        ClassModel model = ClassFile.of().parse(bytes);
        Map<String, Integer> lengths = new HashMap<>();
        for (MethodModel m : model.methods()) {
            int length = m.findAttribute(Attributes.code()).map(c -> c.codeLength()).orElse(0);
            lengths.merge(m.methodName().stringValue(), length, Math::max);
            lengths.put(m.methodName().stringValue() + m.methodType().stringValue(), length);
        }
        return lengths;
    }
}
