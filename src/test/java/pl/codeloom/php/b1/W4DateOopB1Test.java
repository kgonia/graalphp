package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Milestone B1 Stage W4: PHP 8.5.13 ext/date OOP classes (DateTimeInterface, DateTime, DateTimeImmutable,
 * DateTimeZone, DateInterval, DatePeriod, DateError/DateException hierarchy) and procedural aliases in the B1
 * runtime. Every fixture has its .stdout captured verbatim from php:8.5.13-cli and is verified byte-for-byte at both
 * method budgets 7500 and 220, plus across 3 snapshot-restored requests per JVM with 0 live destructibles and 0 GC
 * roots.
 */
class W4DateOopB1Test {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static String run(String name, boolean[] fatal, int budget) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        try {
            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
            fatal[0] = ctx.endedUncaught();
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            return out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(0, ctx.liveDestructibleCount(), name + " live destructibles");
        assertEquals(0, ctx.gcRootCount(), name + " gc roots");
        ctx.shutdown();
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void fixture(String name, boolean expectFatal) throws IOException {
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
        for (int budget : new int[]{7500, 220}) {
            boolean[] fatal = new boolean[1];
            assertEquals(expected, run(name, fatal, budget), name + " budget " + budget);
            assertEquals(expectFatal, fatal[0], name + " fatal flag budget " + budget);
        }
    }

    @Test
    void existingTruffleDateClassesFixturePassesOnB1() throws IOException {
        fixture("w3_3b_truffle/date_classes", false);
    }

    @Test
    void dateTimeCoreAndMutatorsMatchPhp() throws IOException {
        fixture("w4_date_datetime_core", false);
    }

    @Test
    void dateTimeFactoriesDiffAndSerializeMatchPhp() throws IOException {
        fixture("w4_date_datetime_factories", false);
    }

    @Test
    void carbonStyleUserSubclassesMatchPhp() throws IOException {
        fixture("w4_date_carbon_subclass", false);
    }

    @Test
    void dateTimeZoneMatchesPhp() throws IOException {
        fixture("w4_date_zone", false);
    }

    @Test
    void dateIntervalAndDatePeriodMatchPhp() throws IOException {
        fixture("w4_date_interval_period", false);
    }

    @Test
    void proceduralAliasesMatchPhp() throws IOException {
        fixture("w4_date_procedural", false);
    }

    @Test
    void dateExceptionHierarchyAndErrorsMatchPhp() throws IOException {
        fixture("w4_date_exceptions", false);
    }

    @Test
    void round1VirtualReadonlyAndIsoFixesMatchPhp() throws IOException {
        fixture("w4_date_r1_fixes", false);
    }

    @Test
    void userClassImplementingDateTimeInterfaceIsFatal() throws IOException {
        fixture("w4_date_fatal_iface", true);
    }

    @Test
    void threeSnapshotRestoredRequestsPerJvm() throws Exception {
        Path seed = Files.createTempFile("w4-date-seed-", ".php");
        try {
            Files.writeString(seed, "<?php date_default_timezone_set('UTC'); define('W4_DATE_SEED', 1);", StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();

            for (String name : new String[]{
                    "w3_3b_truffle/date_classes",
                    "w4_date_datetime_core",
                    "w4_date_datetime_factories",
                    "w4_date_carbon_subclass",
                    "w4_date_zone",
                    "w4_date_interval_period",
                    "w4_date_procedural",
                    "w4_date_exceptions",
                    "w4_date_r1_fixes"
            }) {
                String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
                byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
                for (int budget : new int[]{7500, 220}) {
                    B1Compiler.CompiledFile compiled = null;
                    for (int request = 1; request <= 3; request++) {
                        var out = new ByteArrayOutputStream();
                        var ctx = new B1RequestContext(out);
                        ctx.restoreFrom(snapshot);
                        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
                        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
                        if (compiled == null) {
                            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
                            compiled = B1Compiler.compileB1(unit, ctx, budget);
                        } else {
                            compiled.install(ctx);
                        }
                        ctx.runCliScript(compiled.entry());
                        assertEquals(expected, out.toString(StandardCharsets.UTF_8),
                                name + " budget " + budget + " request " + request);
                        assertEquals(0, ctx.liveDestructibleCount(),
                                name + " budget " + budget + " request " + request + " live destructibles");
                        assertEquals(0, ctx.gcRootCount(),
                                name + " budget " + budget + " request " + request + " gc roots");
                        ctx.shutdown();
                    }
                }
            }
        } finally {
            Files.deleteIfExists(seed);
        }
    }

    @Test
    void snapshotRestoresCleanLastErrorsAndDefaultTimezoneAcrossRequests() throws Exception {
        Path seed = Files.createTempFile("w4-date-iso-", ".php");
        try {
            Files.writeString(seed, "<?php date_default_timezone_set('Europe/Warsaw');", StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();

            byte[] script = ("""
                    <?php
                    var_dump(date_default_timezone_get(), DateTime::getLastErrors());
                    date_default_timezone_set('America/New_York');
                    DateTime::createFromFormat('Y-m-d', '2024-02-30');
                    var_dump(date_default_timezone_get(), DateTime::getLastErrors()['warning_count']);
                    """).getBytes(StandardCharsets.UTF_8);
            String expected = """
                    string(13) "Europe/Warsaw"
                    bool(false)
                    string(16) "America/New_York"
                    int(1)
                    """;

            for (int budget : new int[]{7500, 220}) {
                B1Compiler.CompiledFile compiled = null;
                for (int request = 1; request <= 3; request++) {
                    var out = new ByteArrayOutputStream();
                    var ctx = new B1RequestContext(out);
                    ctx.restoreFrom(snapshot);
                    if (compiled == null) {
                        var unit = PhpIrLowerer.lowerB1File("/iso.php", script, f -> false, c -> false);
                        compiled = B1Compiler.compileB1(unit, ctx, budget);
                    } else {
                        compiled.install(ctx);
                    }
                    ctx.runCliScript(compiled.entry());
                    assertEquals(expected, out.toString(StandardCharsets.UTF_8),
                            "isolation budget " + budget + " request " + request);
                    assertEquals(0, ctx.liveDestructibleCount());
                    assertEquals(0, ctx.gcRootCount());
                    ctx.shutdown();
                }
            }
        } finally {
            Files.deleteIfExists(seed);
        }
    }
}
