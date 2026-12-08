package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1BootstrapSnapshot;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression test for {@link B1BootstrapSnapshot} restoring constants before evaluating {@code pendingStatics}
 * (WooCommerce's {@code Automattic\WooCommerce\Caching\*::$default_expiration = HOUR_IN_SECONDS}).
 */
class BootstrapFreezeConstantsTest {
    @Test
    void pendingStaticDefaultReferencingGlobalConstantRestoresCleanly() {
        String boot = """
                <?php
                namespace {
                    define('HOUR_IN_SECONDS', 3600);
                }
                namespace Automattic\\WooCommerce\\Caching {
                    class ObjectCache {
                        public static int $static_expiration = HOUR_IN_SECONDS;
                        public int $default_expiration = HOUR_IN_SECONDS;
                    }
                    $GLOBALS['cache'] = new ObjectCache();
                }
                """;
        String resume = """
                <?php
                echo Automattic\\WooCommerce\\Caching\\ObjectCache::$static_expiration, '|',
                     $GLOBALS['cache']->default_expiration, "\\n";
                """;

        B1RequestContext bootCtx = new B1RequestContext(new ByteArrayOutputStream());
        bootCtx.beginCliRequest();
        var bootUnit = PhpIrLowerer.lowerB1File("/boot.php", boot.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        bootCtx.runRequest(() -> B1Compiler.compileB1(bootUnit, bootCtx, 7500).entry().invoke0(bootCtx, null));
        B1BootstrapSnapshot snap = bootCtx.freezeBootstrap();
        bootCtx.shutdown();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext reqCtx = new B1RequestContext(out);
        reqCtx.restoreBootstrap(snap);
        reqCtx.beginCliRequest();
        var resumeUnit = PhpIrLowerer.lowerB1File("/resume.php", resume.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        reqCtx.runRequest(() -> B1Compiler.compileB1(resumeUnit, reqCtx, 7500).entry().invoke0(reqCtx, null));
        reqCtx.shutdown();
        assertEquals(0, reqCtx.liveDestructibleCount());
        assertEquals(0, reqCtx.gcRootCount());
        assertEquals("3600|3600\n", out.toString(StandardCharsets.ISO_8859_1));
    }
}
