package pl.codeloom.php.b1;

import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.b1.runtime.B1Builtin;
import pl.codeloom.php.b1.runtime.B1BuiltinRegistry;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.core.CoreConstants;
import pl.codeloom.php.core.FilterCore;
import pl.codeloom.php.ir.PhpIrLowerer;
import pl.codeloom.php.parser.Translator;
import pl.codeloom.php.parser.zend.ZendParser;
import pl.codeloom.php.runtime.PhpFunction;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W4: Truffle-free ext/filter in {@link FilterCore}, wired into both Truffle PHP and B1
 * ({@code B1FilterBuiltins}). Every fixture is verified byte-for-byte against PHP 8.5.13 at both method budgets 7500
 * and 220, and across 3 snapshot-restored requests per JVM asserting 0 live destructibles and 0 GC roots.
 */
class W4FilterB1Test {
    private static final Path FIXTURES = Path.of("../php-b1/src/test/resources/b1");
    private static final int[] BUDGETS = {7500, 220};
    private static final String[] CLI_FIXTURES = {
            "w4_filter_validate",
            "w4_filter_sanitize",
            "w4_filter_callback_d17",
            "w4_filter_array",
            "w4_filter_input",
    };

    private static byte[] runCli(String name, int budget) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        String logical = "/fixtures/" + name + ".php";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        var unit = PhpIrLowerer.lowerB1File(logical, source, f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
        assertFalse(ctx.endedUncaught(), name + " budget " + budget + ": unexpected uncaught fatal");
        assertEquals(0, ctx.liveDestructibleCount(), name + " budget " + budget + ": live destructibles");
        assertEquals(0, ctx.gcRootCount(), name + " budget " + budget + ": gc roots");
        assertFalse(ctx.builtinState().core().holdsNative(), name + " budget " + budget + ": native handles freed");
        return out.toByteArray();
    }

    private static void installCgiFixtureRequest(B1RequestContext ctx) {
        Map<String, String> server = new LinkedHashMap<>();
        server.put("REQUEST_METHOD", "POST");
        server.put("CONTENT_TYPE", "application/x-www-form-urlencoded");
        server.put("QUERY_STRING", "q=42&msg=%3Cb%3Ehi%3C%2Fb%3E&arr[]=10&arr[]=20");
        server.put("HTTP_COOKIE", "c=cookie+val; enc=a%20b+c; c=second");
        server.put("HTTP_X_CUSTOM", "orig_header");
        server.put("SCRIPT_NAME", "/w4_filter_cgi.php");
        server.put("PHP_SELF", "/w4_filter_cgi.php");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("W4_CGI_ENV", "env_orig_val");
        byte[] body = "p=<b>post</b>&ids[]=1&ids[]=2&ids[]=bad".getBytes(StandardCharsets.UTF_8);
        ctx.installCgiRequest(server, env, body);
    }

    private static byte[] runCgi(int budget) throws IOException {
        String name = "w4_filter_cgi";
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        String logical = "/fixtures/" + name + ".php";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        installCgiFixtureRequest(ctx);
        var unit = PhpIrLowerer.lowerB1File(logical, source, f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
        assertFalse(ctx.endedUncaught(), name + " budget " + budget + ": unexpected uncaught fatal");
        assertEquals(0, ctx.liveDestructibleCount(), name + " budget " + budget + ": live destructibles");
        assertEquals(0, ctx.gcRootCount(), name + " budget " + budget + ": gc roots");
        assertFalse(ctx.builtinState().core().holdsNative(), name + " budget " + budget + ": native handles freed");
        return out.toByteArray();
    }

    private static void assertCliFixture(String name) throws IOException {
        byte[] expected = Files.readAllBytes(FIXTURES.resolve(name + ".stdout"));
        for (int budget : BUDGETS) {
            byte[] actual = runCli(name, budget);
            assertEquals(new String(expected, StandardCharsets.UTF_8), new String(actual, StandardCharsets.UTF_8),
                    name + " text diff at budget " + budget);
            assertArrayEquals(expected, actual, name + " bytes at budget " + budget);
        }
    }

    // ---------------------------------------------------------------- oracle fixtures (budgets 7500 & 220)

    @Test void validateFiltersMatchPhp8513() throws IOException {
        assertCliFixture("w4_filter_validate");
    }

    @Test void sanitizeFiltersMatchPhp8513() throws IOException {
        assertCliFixture("w4_filter_sanitize");
    }

    @Test void callbackAndD17LifecycleMatchPhp8513() throws IOException {
        assertCliFixture("w4_filter_callback_d17");
    }

    @Test void arrayVarAndFlagsMatchPhp8513() throws IOException {
        assertCliFixture("w4_filter_array");
    }

    @Test void cliInputMatchPhp8513() throws IOException {
        assertCliFixture("w4_filter_input");
    }

    @Test void cgiInputSapiMatchesPhp8513() throws IOException {
        byte[] expected = Files.readAllBytes(FIXTURES.resolve("w4_filter_cgi.stdout"));
        for (int budget : BUDGETS) {
            byte[] actual = runCgi(budget);
            assertEquals(new String(expected, StandardCharsets.UTF_8), new String(actual, StandardCharsets.UTF_8),
                    "w4_filter_cgi text diff at budget " + budget);
            assertArrayEquals(expected, actual, "w4_filter_cgi bytes at budget " + budget);
        }
    }

    // ---------------------------------------------------------------- 3 snapshot-restored requests per JVM (budgets 7500 & 220)

    @Test void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-filter-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('W4_FILTER_SEED', 1);", StandardCharsets.UTF_8);
            B1RequestContext base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();
            assertEquals(0, base.liveDestructibleCount());
            assertEquals(0, base.gcRootCount());

            String[] allFixtures = {
                    "w4_filter_validate",
                    "w4_filter_sanitize",
                    "w4_filter_callback_d17",
                    "w4_filter_array",
                    "w4_filter_input",
                    "w4_filter_cgi",
            };

            for (String name : allFixtures) {
                boolean cgi = name.equals("w4_filter_cgi");
                byte[] expected = Files.readAllBytes(FIXTURES.resolve(name + ".stdout"));
                byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
                String logical = "/fixtures/" + name + ".php";

                for (int budget : BUDGETS) {
                    // 1) Reusing a single B1RequestContext across 3 snapshot-restored requests
                    ByteArrayOutputStream reusedOut = new ByteArrayOutputStream();
                    B1CodeCache reusedCache = new B1CodeCache();
                    B1RequestContext reusedCtx = new B1RequestContext(reusedOut);
                    reusedCtx.shareCode(reusedCache);
                    var reusedUnit = PhpIrLowerer.lowerB1File(logical, source, f -> false, c -> false);
                    B1Compiler.CompiledFile reusedCompiled = B1Compiler.compileB1(reusedUnit, reusedCtx, budget);

                    for (int request = 1; request <= 3; request++) {
                        reusedOut.reset();
                        reusedCtx.restoreFrom(snapshot);
                        assertEquals(0, reusedCtx.liveDestructibleCount(),
                                name + " reused before req " + request + " budget " + budget);
                        assertEquals(0, reusedCtx.gcRootCount(),
                                name + " reused roots before req " + request + " budget " + budget);
                        if (cgi) {
                            installCgiFixtureRequest(reusedCtx);
                        }
                        reusedCtx.runCliScript(reusedCompiled.entry());
                        assertArrayEquals(expected, reusedOut.toByteArray(),
                                name + " reused budget " + budget + " request " + request);
                        assertEquals(0, reusedCtx.liveDestructibleCount(),
                                name + " reused budget " + budget + " request " + request + " live destructibles");
                        assertEquals(0, reusedCtx.gcRootCount(),
                                name + " reused budget " + budget + " request " + request + " gc roots");
                    }
                    reusedCtx.shutdown();
                    assertEquals(0, reusedCtx.liveDestructibleCount());
                    assertEquals(0, reusedCtx.gcRootCount());

                    // 2) 3 fresh B1RequestContexts restored from the same snapshot sharing B1CodeCache
                    B1CodeCache sharedCache = new B1CodeCache();
                    B1Compiler.CompiledFile compiled = null;
                    for (int request = 1; request <= 3; request++) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        B1RequestContext ctx = new B1RequestContext(out);
                        ctx.shareCode(sharedCache);
                        ctx.restoreFrom(snapshot);
                        if (cgi) {
                            installCgiFixtureRequest(ctx);
                        }
                        if (compiled == null) {
                            var unit = PhpIrLowerer.lowerB1File(logical, source, f -> false, c -> false);
                            compiled = B1Compiler.compileB1(unit, ctx, budget);
                        } else {
                            compiled.install(ctx);
                        }
                        ctx.runCliScript(compiled.entry());
                        assertArrayEquals(expected, out.toByteArray(),
                                name + " fresh budget " + budget + " request " + request);
                        assertEquals(0, ctx.liveDestructibleCount(),
                                name + " fresh budget " + budget + " request " + request + " live destructibles");
                        assertEquals(0, ctx.gcRootCount(),
                                name + " fresh budget " + budget + " request " + request + " gc roots");
                        ctx.shutdown();
                    }
                }
            }
        } finally {
            Files.deleteIfExists(seed);
        }
    }

    // ---------------------------------------------------------------- memory-safe [&$obj, 'method'] callback

    @Test void referencedReceiverCallbackDroppingSelfIsMemorySafe() {
        String php = """
                <?php
                class Holder {
                    public static array $log = [];
                    public static ?Holder $self = null;
                    public string $tag;
                    public function __construct(string $tag) { $this->tag = $tag; self::$log[] = "+$tag"; }
                    public function __destruct() { self::$log[] = "-$this->tag"; }
                    public function drop(string $v): string {
                        self::$log[] = "enter:$this->tag:$v";
                        self::$self = null;
                        self::$log[] = "alive:$this->tag";
                        return "ok:$v";
                    }
                }
                Holder::$self = new Holder("r1");
                $cb = [&Holder::$self, "drop"];
                echo filter_var("val", FILTER_CALLBACK, ["options" => $cb]), "\\n";
                Holder::$log[] = "after_call";
                unset($cb);
                echo implode(",", Holder::$log), "\\n";
                """;
        String expected = "ok:val\n+r1,enter:r1:val,alive:r1,-r1,after_call\n";
        for (int budget : BUDGETS) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            B1RequestContext ctx = new B1RequestContext(out);
            var unit = PhpIrLowerer.lowerB1File("/fixtures/ref_recv.php", php.getBytes(StandardCharsets.UTF_8),
                    f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "budget " + budget);
            assertEquals(0, ctx.liveDestructibleCount(), "budget " + budget);
            assertEquals(0, ctx.gcRootCount(), "budget " + budget);
        }
    }

    // ---------------------------------------------------------------- registry & constants contract

    @Test void registryAndConstantsMatchPhp8513() {
        Map<String, B1Builtin> table = B1BuiltinRegistry.table();
        Set<String> expectedBuiltins = Set.of(
                "filter_has_var", "filter_input", "filter_var",
                "filter_input_array", "filter_var_array", "filter_list", "filter_id");
        for (String fn : expectedBuiltins) {
            assertNotNull(table.get(fn), "missing B1 builtin: " + fn);
        }
        assertEquals(2, table.get("filter_has_var").required);
        assertEquals(2, table.get("filter_has_var").max);
        assertEquals(2, table.get("filter_input").required);
        assertEquals(4, table.get("filter_input").max);
        assertEquals(1, table.get("filter_var").required);
        assertEquals(3, table.get("filter_var").max);
        assertEquals(1, table.get("filter_input_array").required);
        assertEquals(3, table.get("filter_input_array").max);
        assertEquals(1, table.get("filter_var_array").required);
        assertEquals(3, table.get("filter_var_array").max);
        assertEquals(0, table.get("filter_list").max);
        assertEquals(1, table.get("filter_id").required);

        assertEquals(0L, CoreConstants.value("INPUT_POST"));
        assertEquals(1L, CoreConstants.value("INPUT_GET"));
        assertEquals(2L, CoreConstants.value("INPUT_COOKIE"));
        assertEquals(4L, CoreConstants.value("INPUT_ENV"));
        assertEquals(5L, CoreConstants.value("INPUT_SERVER"));
        assertEquals(257L, CoreConstants.value("FILTER_VALIDATE_INT"));
        assertEquals(258L, CoreConstants.value("FILTER_VALIDATE_BOOLEAN"));
        assertEquals(258L, CoreConstants.value("FILTER_VALIDATE_BOOL"));
        assertEquals(513L, CoreConstants.value("FILTER_SANITIZE_STRING"));
        assertEquals(513L, CoreConstants.value("FILTER_SANITIZE_STRIPPED"));
        assertEquals(516L, CoreConstants.value("FILTER_DEFAULT"));
        assertEquals(516L, CoreConstants.value("FILTER_UNSAFE_RAW"));
        assertEquals(1024L, CoreConstants.value("FILTER_CALLBACK"));
        assertEquals(0x08000000L, CoreConstants.value("FILTER_NULL_ON_FAILURE"));
        assertEquals(0x10000000L, CoreConstants.value("FILTER_THROW_ON_FAILURE"));
        assertEquals(0x20000000L, CoreConstants.value("FILTER_FLAG_GLOBAL_RANGE"));
        assertNotNull(CoreConstants.deprecation("FILTER_SANITIZE_STRING"));
        assertNotNull(CoreConstants.deprecation("FILTER_SANITIZE_STRIPPED"));
        assertNull(CoreConstants.deprecation("FILTER_DEFAULT"));
    }

    // ---------------------------------------------------------------- Truffle PHP dual-backend verification

    private static byte[] runTruffleLogical(String logical, byte[] php) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Context context = Context.newBuilder("php")
                .allowAllAccess(true)
                .allowExperimentalOptions(true)
                .option("php.Parser", "java")
                .arguments("php", new String[]{logical})
                .out(out)
                .build()) {
            context.initialize("php");
            context.enter();
            try {
                PhpContext ctx = PhpContext.get(null);
                var source = com.oracle.truffle.api.source.Source.newBuilder(
                        "php", new String(php, StandardCharsets.UTF_8), logical).build();
                var parsed = ZendParser.parse(php);
                var root = new Translator(ctx.getLanguage(), logical, source, false)
                        .translateFile(parsed.ast(), () -> ZendParser.parse(php).ast(), parsed.diagnostics());
                root.getCallTarget().call(new Object[PhpFunction.ARG_FIRST]);
                ctx.endScript();
            } finally {
                context.leave();
            }
        }
        return out.toByteArray();
    }

    @Test void truffleAdapterMatchesPhp8513WithZeroRegressions() throws Exception {
        for (String name : new String[]{"w4_filter_validate", "w4_filter_sanitize", "w4_filter_array", "w4_filter_input"}) {
            byte[] php = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
            byte[] expected = Files.readAllBytes(FIXTURES.resolve(name + ".stdout"));
            byte[] actual = runTruffleLogical("/fixtures/" + name + ".php", php);
            assertEquals(new String(expected, StandardCharsets.UTF_8), new String(actual, StandardCharsets.UTF_8),
                    "Truffle " + name);
            assertArrayEquals(expected, actual, "Truffle bytes " + name);
        }

        // Verify Truffle's compile-time non-folding of deprecated FILTER_SANITIZE_STRING / FILTER_SANITIZE_STRIPPED
        byte[] smokeDep = Files.readAllBytes(Path.of("../tests/smoke/filter-deprecated.php"));
        String depOut = new String(runTruffleLogical("/smoke/filter-deprecated.php", smokeDep), StandardCharsets.UTF_8);
        String expectedDep = """

                Deprecated: Constant FILTER_SANITIZE_STRING is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 10
                int(513)

                Deprecated: Constant FILTER_SANITIZE_STRIPPED is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 11
                int(513)

                Deprecated: Constant FILTER_SANITIZE_STRING is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 13
                string(11) "&#39;x&#39;"

                Deprecated: Constant FILTER_SANITIZE_STRING is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 13
                string(11) "&#39;x&#39;"

                Deprecated: Constant FILTER_SANITIZE_STRIPPED is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 15
                int(513)
                bool(true)
                int(514)

                Deprecated: Constant FILTER_SANITIZE_STRING is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 16
                int(513)
                int(1)
                handled: 8192 Constant FILTER_SANITIZE_STRING is deprecated since 8.1, use htmlspecialchars() instead
                int(513)
                int(513)

                Deprecated: Constant FILTER_SANITIZE_STRING is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 30
                int(513)
                int(516)

                Deprecated: Constant FILTER_SANITIZE_STRIPPED is deprecated since 8.1, use htmlspecialchars() instead in FILE on line 32
                string(3) "own"
                int(513)
                """;
        assertEquals(expectedDep, depOut, "Truffle tests/smoke/filter-deprecated.php");
    }
}
