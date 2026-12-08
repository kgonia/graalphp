package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Regression tests for PHPUnit 12 builtins: get_declared_classes/interfaces/traits, gc_status, memory_reset_peak_usage. */
class PhpUnitBuiltinsTest {
    @Test
    void declaredTypesAndGcBuiltins() {
        String code = """
                <?php
                interface MyIface {}
                trait MyTrait {}
                class MyClass implements MyIface { use MyTrait; }
                class_alias(MyClass::class, 'MyClassAlias');

                $classes = get_declared_classes();
                $ifaces = get_declared_interfaces();
                $traits = get_declared_traits();

                echo in_array('MyClass', $classes, true) ? 'C1' : 'C0';
                echo in_array('MyClassAlias', $classes, true) ? ':A1' : ':A0';
                echo in_array('MyIface', $classes, true) ? ':IC1' : ':IC0';
                echo in_array('MyIface', $ifaces, true) ? ':I1' : ':I0';
                echo in_array('MyTrait', $traits, true) ? ':T1' : ':T0';

                gc_disable();
                $d = gc_enabled() ? '1' : '0';
                gc_enable();
                $e = gc_enabled() ? '1' : '0';
                $st = gc_status();
                $m = gc_mem_caches();
                $r = memory_reset_peak_usage();
                echo '|gc=', $d, $e, '|keys=', count($st), '|thresh=', $st['threshold'],
                     '|mem=', $m, '|reset=', ($r === null ? 'null' : 'other'), "\\n";
                """;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File("/phpunit_builtins.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        assertEquals("C1:A0:IC0:I1:T1|gc=01|keys=12|thresh=10001|mem=0|reset=null\n",
                out.toString(StandardCharsets.ISO_8859_1));
    }
}
