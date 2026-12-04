package pl.codeloom.php.b1;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

/** The stdout files come from php:8.5.13-cli. Each compiled fixture runs in three restored requests per budget. */
class W4PdoB1Test {
    private static final Path FIXTURES = Path.of("src/test/resources/b1/pdo");

    @ParameterizedTest
    @ValueSource(strings = {"crud", "attributes", "bindings", "fetch", "iteration", "errors", "lifetime", "exit", "exception", "r1_fixes", "mysql"})
    void matchesOracleAcrossRestores(String fixture) throws Exception {
        String source = Files.readString(FIXTURES.resolve(fixture + ".php"));
        if (fixture.equals("mysql")) {
            String port = System.getenv("W4_PDO_MYSQL_TEST_PORT");
            Assumptions.assumeTrue(port != null, "requires a disposable local MariaDB with the pdo test database");
            source = source.replace("port=3306;", "port=" + Integer.parseInt(port) + ";");
        }
        byte[] expected = Files.readAllBytes(FIXTURES.resolve(fixture + ".stdout"));
        boolean fileBacked = source.contains("target/w4-pdo-fixture.sqlite");
        Path database = fileBacked ? Files.createTempFile(Path.of("target"), "w4-pdo-", ".sqlite") : null;
        try {
            if (fileBacked) {
                try (var db = DriverManager.getConnection("jdbc:sqlite:" + database); var st = db.createStatement()) {
                    st.execute("CREATE TABLE t(v)");
                }
                source = source.replace("target/w4-pdo-fixture.sqlite", database.toString().replace('\\', '/'));
            }
            String name = "/fixtures/" + fixture + ".php";
            var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
            for (int budget : new int[]{7500, 220}) {
                var out = new ByteArrayOutputStream();
                var ctx = new B1RequestContext(out);
                var snapshot = ctx.freezePureData();
                ctx.restoreFrom(snapshot);
                var entry = B1Compiler.compileB1(unit, ctx, budget).entry();
                for (int round = 1; round <= 3; round++) {
                    if (round > 1) ctx.restoreFrom(snapshot);
                    out.reset();
                    ctx.runCliScript(entry);
                    String label = fixture + ", budget " + budget + ", request " + round;
                    if (!java.util.Arrays.equals(expected, out.toByteArray()))
                        assertEquals(new String(expected, StandardCharsets.UTF_8), out.toString(StandardCharsets.UTF_8), label);
                    assertArrayEquals(expected, out.toByteArray(), label);
                    assertEquals(fixture.equals("exit") ? 17 : 0, ctx.exitStatus(), label);
                    assertEquals(0, ctx.liveDestructibleCount(), label);
                    assertEquals(0, ctx.gcRootCount(), label);
                    assertEquals(0, ctx.builtinState().openPdoConnectionCount(), label);
                    if (fileBacked) {
                        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database); var st = db.createStatement()) {
                            st.execute("BEGIN EXCLUSIVE");
                            try (var rows = st.executeQuery("SELECT count(*) FROM t")) {
                                assertTrue(rows.next());
                                assertEquals(0, rows.getLong(1), label);
                            }
                        }
                    }
                }
            }
        } finally {
            if (fileBacked) Files.deleteIfExists(database);
        }
    }
}
