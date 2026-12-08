package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression tests for the 4 gaps surfaced by running laravel/framework v13.42's PHPUnit 12 tests/Support suite on B1:
 * Serializable::unserialize(string $data): void, getmypid(), range() of strings/floats, and ini_set('precision').
 */
class LaravelPhpUnitGapsTest {
    @Test
    void serializableGetmypidRangeAndPrecision() {
        String code = """
                <?php
                class MyUuid implements Serializable {
                    public string $v = '';
                    public function serialize(): ?string { return $this->v; }
                    public function unserialize(string $data): void { $this->v = $data; }
                }
                $u = new MyUuid();
                $u->unserialize('abc');
                $pid = getmypid();
                $az = implode('', range('a', 'e'));
                $rev = implode('', range('e', 'a', 2));
                $numStr = implode(',', range('1', '3'));
                $flt = implode(',', range(0.0, 1.0, 0.5));
                $old = ini_set('precision', '17');
                $now = ini_get('precision');
                echo $u->serialize(), '|', ($pid > 0 ? 'PID' : 'NO'), '|', $az, '|', $rev, '|',
                     $numStr, '|', $flt, '|', $old, '->', $now, "\\n";
                """;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File("/laravel_gaps.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        assertEquals("abc|PID|abcde|eca|1,2,3|0,0.5,1|14->17\n", out.toString(StandardCharsets.ISO_8859_1));
    }
}
