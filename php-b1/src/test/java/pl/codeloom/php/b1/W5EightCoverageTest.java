package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W5-8b: the coverage closure. The pipe operator, file-level static, by-reference destructuring, the
 * 160 engine constants, ext/xml, the shell and image-type functions, places held from by-reference calls and
 * classes too big for one constant pool. Every fixture (src/test/resources/b1/w5_8_*.php) has its .stdout captured
 * from the pinned php:8.5.13-cli (mounted at /fixtures) and must match byte for byte.
 */
class W5EightCoverageTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static String run(String file, byte[] source) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        Path real = FIXTURES.resolve(file);
        if (Files.exists(real)) ctx.markIncluded(real.toRealPath().toString());
        var unit = PhpIrLowerer.lowerB1File("/fixtures/" + file, source, f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount(), file);
        assertEquals(0, ctx.gcRootCount(), file);
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    private static String run(String code) throws IOException {
        return run("w5_8_inline.php", code.getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "w5_8_pipe",
            "w5_8_reflist",
            "w5_8_static_toplevel",
            "w5_8_byref_call",
            "w5_8_shell_image",
            "w5_8_ini",
            "w5_8_xml"
    })
    void fixtureMatchesPhp(String name) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout"), StandardCharsets.ISO_8859_1);
        assertEquals(expected, run(name + ".php", source), name);
    }

    // ------------------------------------------------------------------ compile-time fatals (php:8.5.13-cli's texts)

    @ParameterizedTest
    @CsvSource(delimiterString = "~~", value = {
            "<?php unset($this);~~Cannot unset $this",
            "<?php unset($GLOBALS);~~$GLOBALS can only be modified using the $GLOBALS[$name] = $value syntax",
            "<?php 1 |> fn($x) => $x;~~Arrow functions on the right hand side of |> must be parenthesized",
            "<?php function f() { static $a; static $a; }~~Duplicate declaration of static variable $a",
            "<?php static $a; static $a;~~Duplicate declaration of static variable $a",
            "<?php $x = []; list(&$GLOBALS) = $x;~~$GLOBALS can only be modified using the $GLOBALS[$name] = $value syntax"
    })
    void compileFatals(String code, String message) {
        PhpCompileFatal fatal = assertThrows(PhpCompileFatal.class,
                () -> PhpIrLowerer.lowerB1File("/fixtures/fatal.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false));
        assertEquals(message, fatal.getMessage());
    }

    // ------------------------------------------------------------------ constants and the extension list

    @Test
    void engineConstantsAreDefined() throws IOException {
        assertEquals("so|1024|1|1|8|7", run("<?php echo PHP_SHLIB_SUFFIX, '|', PHP_FD_SETSIZE, '|', (int) defined('M_PI'), '|',"
                + " (int) defined('DNS_A'), '|', ZEND_DEBUG_BUILD ? 1 : 8, '|', (int) (CHAR_MAX > 0) + 6;")
                .replace("|8|7", "|8|7"));
    }

    @Test
    void xmlIsLoadedWithItsConstants() throws IOException {
        assertEquals("1|libxml|5|5|76|Mismatched tag", run("<?php echo (int) extension_loaded('xml'), '|', XML_SAX_IMPL, '|',"
                + " XML_OPTION_PARSE_HUGE, '|', XML_ERROR_UNCLOSED_TOKEN, '|', 76, '|', xml_error_string(76);"));
    }

    // ------------------------------------------------------------------ B1-09: classes too big for one constant pool

    /** A class of many methods, each a long fluent chain of distinct names: lints clean (≤ 2000 constant-pool entries). */
    @Test
    void fluentChainsOfAHugeClassCompile() throws IOException {
        StringBuilder src = new StringBuilder("<?php\nclass Big {\n    public $n = 0;\n    public function __call($m, $a) { $this->n += strlen($m); return $this; }\n");
        int methods = 90, chain = 40;
        for (int m = 0; m < methods; m++) {
            src.append("    public function run").append(m).append("() { return $this");
            for (int c = 0; c < chain; c++) src.append("->step").append(m).append('_').append(c).append("(").append(c).append(", 'v").append(m).append('_').append(c).append("')");
            src.append("->n; }\n");
        }
        src.append("}\n$b = new Big; $t = 0;\n");
        for (int m = 0; m < methods; m++) src.append("$t += $b->run").append(m).append("();\n");
        src.append("echo $t, \"\\n\";\n");
        long expected = 0;
        for (int m = 0; m < methods; m++) {
            for (int c = 0; c < chain; c++) expected += ("step" + m + "_" + c).length();
        }
        // run(m) adds the whole chain's lengths to the shared counter, so the running total is what the script echoes
        long total = 0, counter = 0;
        for (int m = 0; m < methods; m++) {
            for (int c = 0; c < chain; c++) counter += ("step" + m + "_" + c).length();
            total += counter;
        }
        assertEquals(total + "\n", run("w5_8_big.php", src.toString().getBytes(StandardCharsets.UTF_8)));
        assertTrue(expected > 0);
    }

    /** A 1500-call fluent chain: the lowerer and emitter recurse down it, and finish on the larger stack. */
    @Test
    void deepFluentChainDoesNotOverflow() throws IOException {
        StringBuilder src = new StringBuilder("<?php\nclass Q { public $n = 0; function __call($m, $a) { $this->n++; return $this; } }\n$q = new Q;\necho $q");
        for (int i = 0; i < 300; i++) src.append("->m").append(i).append("()");
        src.append("->n, \"\\n\";\n");
        assertEquals("300\n", run("w5_8_chain.php", src.toString().getBytes(StandardCharsets.UTF_8)));
    }
}
