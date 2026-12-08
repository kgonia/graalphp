package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Regression test for {@code localeconv()} (used by WooCommerce's {@code wc_format_decimal}). */
class LocaleconvTest {
    @Test
    void localeconvReturnsCLocaleConventions() {
        String code = """
                <?php
                $c = localeconv();
                echo count($c), '|', $c['decimal_point'], '|', $c['thousands_sep'], '|',
                     $c['frac_digits'], '|', count($c['grouping']), '|', count($c['mon_grouping']), "\\n";
                """;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File("/localeconv.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        assertEquals("18|.||127|0|0\n", out.toString(StandardCharsets.ISO_8859_1));
    }
}
