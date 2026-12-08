package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression test for passing {@code $this} to a by-reference parameter ({@code function read(&$data)}), as used by
 * WooCommerce's {@code WC_Data_Store::read($this)} in {@code WC_Customer::__construct}. PHP 8.5 passes {@code $this}
 * silently by value (no Error, no Notice, and reassigning the parameter inside the callee does not rebind {@code $this}).
 */
class ThisByRefTest {
    private static String run(String code) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File("/this_by_ref.php", code.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runCliScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    @Test
    void thisPassedToByRefDirectNamedDynamicAndGenerator() {
        String code = """
                <?php
                error_reporting(E_ALL);
                $notices = [];
                set_error_handler(function($errno, $errstr) use (&$notices) {
                    $notices[] = $errno . ':' . $errstr;
                    return true;
                });

                class Store {
                    public function read(&$data, ...$rest) {
                        $data->loaded += 1;
                        $data = 123;
                        return gettype($data) . ':' . count($rest);
                    }
                    public function readNamed(&$data) {
                        $data->loaded += 10;
                        $data = 'reassigned';
                        return gettype($data);
                    }
                }

                class Customer {
                    public int $loaded = 0;
                    private Store $store;
                    public function __construct() {
                        $this->store = new Store();
                    }
                    public function runDirect() {
                        $r1 = $this->store->read($this);
                        $r2 = $this->store->readNamed(data: $this);
                        $fn = [$this->store, 'read'];
                        $r3 = $fn($this);
                        $extra = [1, 2];
                        $r4 = $this->store->read($this, ...$extra);
                        echo $r1, '|', $r2, '|', $r3, '|', $r4, '|', get_class($this), '|', $this->loaded, "\\n";
                    }
                    public function runGen() {
                        yield $this->store->read($this);
                        yield get_class($this) . ':' . $this->loaded;
                    }
                }

                $c = new Customer();
                $c->runDirect();
                foreach ($c->runGen() as $v) {
                    echo $v, "\\n";
                }
                echo 'notices=', count($notices), "\\n";
                """;
        assertEquals(
                "integer:0|string|integer:0|integer:2|Customer|13\ninteger:0\nCustomer:14\nnotices=0\n",
                run(code)
        );
    }

    @Test
    void nonThisLiteralStillThrowsByRefError() {
        String code = """
                <?php
                class Store {
                    public function read(&$data) {}
                }
                try {
                    (new Store())->read(42);
                    echo "NO_ERROR\\n";
                } catch (Error $e) {
                    echo $e->getMessage(), "\\n";
                }
                """;
        assertEquals("Store::read(): Argument #1 ($data) could not be passed by reference\n", run(code));
    }
}
