package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.b1.runtime.B1Array;
import pl.codeloom.php.b1.runtime.B1BootstrapSnapshot;
import pl.codeloom.php.b1.runtime.B1Bytes;
import pl.codeloom.php.b1.runtime.B1Frame;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * exp020: the per-context static property table (Class::$name, and self::$name and parent::$name in a method of one
 * class), class-keyed sites scoped to such a method (self::/parent:: static calls, protected and private class
 * constants and static properties), B1Types.accept's kind-first type check and B1Frame.checkFast's outlined checks.
 * Every script under {@code b1/exp020} has its PHP 8.5.13 CLI output beside it ({@code NAME.stdout}, paths cut to the
 * file name; resume.stdout is boot.php then resume.php in one PHP run). Each mode must reproduce it byte for byte and
 * leave no GC roots or live destructibles: a context of its own (at two outline budgets), b1.slow, a shared code
 * cache cold and warm, one worker context over several requests (restoreFrom), --mode=freeze (restoreBootstrap) and
 * workers on one registry at once.
 */
class Exp020StaticAndTypesTest {
    private static final Path RESOURCES = Path.of("src/test/resources/b1/exp020");
    /** Every script that runs alone (boot.php and resume.php run as the freeze pair). */
    private static final List<String> SCRIPTS = List.of("static_props", "scoped_sites", "types_weak", "types_strict",
            "request_a", "request_b");

    @TempDir Path work;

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

    private static String runPhp(Path file, B1CodeCache cache, boolean slow, int budget) {
        if (slow) System.setProperty("b1.slow", "true");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            if (cache != null) ctx.shareCode(cache);
            B1Object.release(ctx, B1Compiler.runScript(ctx, file, budget));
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
    @ValueSource(strings = {"static_props", "scoped_sites", "types_weak", "types_strict", "request_a", "request_b"})
    void matchesPhpAloneSlowAndOnASharedCodeCache(String name) throws IOException {
        Path file = script(name);
        String expected = expected(name);
        assertEquals(expected, runPhp(file, null, false, 7500), name + ": own context");
        assertEquals(expected, runPhp(file, null, false, 220), name + ": own context, budget 220");
        assertEquals(expected, runPhp(file, null, true, 7500), name + ": b1.slow");
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runPhp(file, cache, false, 7500), name + ": shared code, cold");
        assertEquals(expected, runPhp(file, cache, false, 7500), name + ": shared code, warm");
    }

    /**
     * One worker context, php-fpm style: restoreFrom before each request. request_a and request_b declare Shared
     * with the same static properties, constants and methods at other visibilities (and request_a rebinds
     * Shared::$v by =&); static_props rebinds statics and leaves objects in them for shutdown: a slot one request
     * linked must not answer the next.
     */
    @Test void restoreFromDropsEveryRequestsStaticSlots() throws IOException {
        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.shareCode(cache);
        B1Snapshot clean = ctx.freezePureData();
        Map<String, Path> files = new HashMap<>();
        for (String name : SCRIPTS) files.put(name, script(name));
        // types_weak.php runs once: its class_alias outlives restoreFrom (exp019's baseline does the same)
        List<String> order = List.of("request_a", "request_b", "request_a", "static_props", "request_b", "scoped_sites",
                "request_a", "static_props", "types_strict", "request_b", "scoped_sites", "types_weak", "request_a",
                "types_strict", "static_props", "request_b");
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
     * --mode=freeze: requests restore a bootstrap whose classes' statics the bootstrap itself changed. Each resume
     * request changes them again, rebinds Cfg::$count to a local by =& and declares a class of its own: the next
     * restore starts from the bootstrap's values, its slots linked anew.
     */
    @Test void restoreBootstrapRequestsLinkTheBootstrapsStaticsAnew() throws IOException {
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
        Map<String, Path> files = Map.of("resume", resume, "request_a", script("request_a"), "request_b", script("request_b"),
                "static_props", script("static_props"));
        List<String> order = List.of("resume", "resume", "request_a", "resume", "static_props", "request_b", "request_a",
                "resume", "static_props", "resume");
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
    @Test void workersOnOneRegistryEachLinkTheirOwnSlots() throws Exception {
        Map<String, Path> files = new HashMap<>();
        Map<String, String> expected = new HashMap<>();
        for (String name : SCRIPTS) { files.put(name, script(name)); expected.put(name, expected(name)); }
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
                        for (int k = 0; k < SCRIPTS.size(); k++) {
                            String name = SCRIPTS.get((first + k) % SCRIPTS.size());
                            String actual = runPhp(files.get(name), shared, false, 7500);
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

    /** Scoped keys are their own: the same class and member from another scope, or from none, is another id. */
    @Test void registryKeepsScopedKeysApart() {
        B1Symbols symbols = new B1Symbols();
        assertEquals(0, symbols.ofStaticProperty("A", "p", null));
        assertEquals(1, symbols.ofStaticProperty("A", "p", "a"));
        assertEquals(2, symbols.ofStaticProperty("A", "p", "b"));
        assertEquals(3, symbols.ofStaticProperty("A", "P", null), "property names are case-sensitive");
        assertEquals(1, symbols.ofStaticProperty("A", "p", "a"));
        assertEquals(new B1Symbols.StaticPropertyKey("A", "p", "b"), symbols.staticProperty(2));
        assertEquals(0, symbols.ofClassConstant("A", "X"));
        assertEquals(1, symbols.ofClassConstant("A", "X", "a"));
        assertEquals(0, symbols.ofClassConstant("A", "X", null), "the two-argument key is the unscoped one");
        assertEquals(new B1Symbols.ClassConstantKey("A", "X", "a"), symbols.classConstant(1));
        assertEquals(0, symbols.ofStaticMethod("self", "m", "m"));
        assertEquals(1, symbols.ofStaticMethod("self", "m", "m", "a"));
        assertEquals(2, symbols.ofStaticMethod("self", "m", "m", "b"));
        assertEquals(new B1Symbols.StaticMethodKey("self", "m", "m", "b"), symbols.staticMethod(2));
        for (int i = 0; i < 300; i++) assertEquals(i + 4, symbols.ofStaticProperty("C" + i, "p", null));
        assertEquals(new B1Symbols.StaticPropertyKey("C299", "p", null), symbols.staticProperty(303));
        assertNotEquals(symbols.ofStaticProperty("A", "p", null), symbols.ofStaticProperty("A", "p", "a"));
    }

    /**
     * Which sites the emitter scopes: a method of one class keys self::, parent:: and its own class's and parent's
     * names by that class; a trait's method (whose self and parent are each using class's), a closure (rebound by
     * Closure::bind) and static:: (the called class) are not scoped, and a trait's self:: gets no site at all.
     */
    @Test void onlyMethodsOfOneClassGetScopedSites() throws IOException {
        Path file = work.resolve("emitted.php");
        Files.writeString(file, """
                <?php
                class EP { protected static $pp = 'pp'; protected const PC = 'pc'; protected static function pm() { return 'pm'; } }
                class EC extends EP {
                    private static $own = 'own';
                    public static function viaSelf() { return self::$own . self::$pp . self::PC . self::pm(); }
                    public static function viaParent() { return parent::$pp . parent::PC . parent::pm(); }
                    public static function viaName() { return EC::$own . EP::$pp; }
                    public static function viaStatic() { return static::$pp . static::PC . static::pm(); }
                    public static function closure() { return (function () { return EP::$pp; })(); }
                }
                trait ET { public static function t() { return self::$tp . self::TC . self::tm(); }
                    public static $tp = 'tp'; const TC = 'tc'; private static function tm() { return 'tm'; } }
                class EU { use ET; }
                echo EC::viaSelf(), EC::viaParent(), EC::viaName(), EC::viaStatic(), EC::closure(), EU::t(), "\\n";
                """);
        B1CodeCache cache = new B1CodeCache();
        assertEquals("ownpppcpmpppcpmownpppppcpmpptptctm\n", runPhp(file, cache, false, 7500));
        B1Symbols s = cache.symbols();
        // the lowering writes self::$name, self::NAME and parent::$name, parent::NAME as the classes' names
        assertTrue(hasProperty(s, "EC", "own", "ec"), "self::$own");
        assertTrue(hasProperty(s, "EC", "pp", "ec"), "self::$pp");
        assertTrue(hasProperty(s, "EP", "pp", "ec"), "parent::$pp and EP::$pp");
        assertTrue(hasConstant(s, "EC", "PC", "ec"), "self::PC");
        assertTrue(hasConstant(s, "EP", "PC", "ec"), "parent::PC");
        assertTrue(hasMethod(s, "self", "pm", "ec"), "self::pm()");
        assertTrue(hasMethod(s, "parent", "pm", "ec"), "parent::pm()");
        assertTrue(hasProperty(s, "EP", "pp", null), "the closure's EP::$pp is unscoped");
        assertFalse(hasProperty(s, "EP", "pp", "ep"), "the closure has no scope of its own");
        assertFalse(hasProperty(s, "static", "pp", "ec"), "static::$pp");
        assertFalse(hasMethod(s, "static", "pm", "ec"), "static::pm()");
        assertFalse(hasConstant(s, "static", "PC", "ec"), "static::PC");
        for (String scope : new String[] {"et", "eu", null}) {
            assertFalse(hasProperty(s, "self", "tp", scope), "trait self::$tp " + scope);
            assertFalse(hasConstant(s, "self", "TC", scope), "trait self::TC " + scope);
            assertFalse(hasMethod(s, "self", "tm", scope), "trait self::tm() " + scope);
        }
    }

    // Ids of each kind are dense: a key the run emitted has an id below a probe key added after it.
    private static int probes;
    private static boolean hasProperty(B1Symbols s, String cls, String name, String scope) {
        int probe = s.ofStaticProperty("\0probe" + ++probes, "p", null);
        return s.ofStaticProperty(cls, name, scope) < probe;
    }
    private static boolean hasConstant(B1Symbols s, String cls, String name, String scope) {
        int probe = s.ofClassConstant("\0probe" + ++probes, "C", null);
        return s.ofClassConstant(cls, name, scope) < probe;
    }
    private static boolean hasMethod(B1Symbols s, String cls, String method, String scope) {
        int probe = s.ofStaticMethod("\0probe" + ++probes, "m", "m", null);
        return s.ofStaticMethod(cls, method, method, scope) < probe;
    }

    /**
     * The hot entry points stay within C2's MaxInlineSize (35 B), their miss paths out of line, and the brief's
     * guardrails (exp019's entry points, B1Array.release, B1Bytes.sealed) hold.
     */
    @Test void hotEntryPointsFitTheInliningLimit() throws IOException {
        Map<String, Integer> context = codeLengths(B1RequestContext.class);
        for (String method : List.of("staticPropertyAt", "staticPropertyWAt", "staticPropertyAssignAt", "constantAt",
                "classConstantAt", "staticMethodAt", "instanceOfAt", "parsedTypeAt", "prepareStatic"))
            assertTrue(context.get(method) <= 35, method + " " + context.get(method) + " B");
        int checkFast = codeLengths(B1Frame.class).get("checkFast");
        assertTrue(checkFast <= 35, "B1Frame.checkFast " + checkFast + " B");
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
