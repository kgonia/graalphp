package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.core.CoreConstants;
import pl.codeloom.php.ir.PhpIrLowerer;
import pl.codeloom.php.ir.UnmodeledConstants;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Krok B: what WordPress K8 needed of B1 beyond W5. Engine constants are PHP 8.5.13's for the extensions B1 loads
 * (any other name is the script's to define), a class past B1-09's constant pool pools its string literals and packs
 * long array literals, ini_get() knows php-cli's settings, ob_start() takes any flags, extension_loaded() is false
 * for an extension B1 does not have, and SPL has RegexIterator. The fixtures' .stdout are PHP 8.5.13's.
 */
class W5KrokBTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    /** Runs a script at B1's language level (B1Main -Db1.extended=true), shutting the request down. */
    private static String run(String name, String source) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        ctx.runScript(script(ctx, name, source));
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static B1Callable script(B1RequestContext ctx, String name, String source) {
        return B1Compiler.compileB1(PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8),
                f -> false, c -> false), ctx, 7500).entry();
    }

    private static void fixture(String name) throws IOException {
        String source = Files.readString(FIXTURES.resolve(name + ".php"));
        assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run("/fixtures/" + name + ".php", source), name);
    }

    /** A script B1 stops: the request still shuts down cleanly. Returns the message. */
    private static String declined(String name, String source) {
        B1RequestContext ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Callable entry = script(ctx, name, source);
        var stop = assertThrows(B1RequestContext.Unsupported.class, () -> ctx.runScript(entry), name);
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return stop.getMessage();
    }

    /** MB_IN_BYTES and IMG_AVIF are the script's, IMAGETYPE_AVIF and the like fold, an undefined name throws Error. */
    @Test void userConstantsBesideEngineConstants() throws IOException {
        fixture("w5_krokb_constants");
    }

    /** A name PHP predefines for a loaded extension that B1 has no value for stops, wherever the script names it. */
    @Test void unmodeledEngineConstantsStop() {
        var lowering = assertThrows(PhpIrLowerer.UnsupportedIr.class, () -> PhpIrLowerer.lowerB1File("t.php",
                "<?php echo PCRE_VERSION;".getBytes(StandardCharsets.UTF_8), f -> false, c -> false));
        assertEquals("AST_CONST@1 (engine constant): PCRE_VERSION", lowering.getMessage());
        assertTrue(declined("define.php", "<?php define('PHP_BINDIR', '/x');").contains("PHP_BINDIR"));
        assertTrue(declined("defined.php", "<?php var_dump(defined('MHASH_XXH3'));").contains("MHASH_XXH3"));
        assertTrue(declined("constant.php", "<?php var_dump(constant('PCRE_JIT_SUPPORT'));").contains("PCRE_JIT_SUPPORT"));
    }

    /** The unmodeled list holds only names B1 has no value for, and none of an extension B1 does not load. */
    @Test void unmodeledConstantsAreExactlyTheUnvalued() {
        List<String> valued = new ArrayList<>();
        for (String name : UnmodeledConstants.names()) {
            if (CoreConstants.value(name) != null) valued.add(name);
        }
        assertEquals(List.of(), valued);
        for (String absent : List.of("MB_IN_BYTES", "IMG_AVIF", "IMG_WEBP", "PHP_SESSION_ACTIVE", "SID", "ICONV_IMPL",
                "STREAM_CRYPTO_METHOD_TLS_CLIENT", "FILEINFO_MIME_TYPE")) {
            assertFalse(UnmodeledConstants.contains(absent), absent);
        }
        for (String folded : List.of("IMAGETYPE_AVIF", "PHP_OUTPUT_HANDLER_STDFLAGS", "INFO_MODULES", "CREDITS_ALL",
                "STREAM_CRYPTO_METHOD_TLS_CLIENT", "STREAM_CLIENT_CONNECT")) {
            assertNotNull(CoreConstants.value(folded), folded);
            assertFalse(UnmodeledConstants.contains(folded), folded);
        }
    }

    /** ob_start's CLEANABLE, FLUSHABLE and REMOVABLE in any combination, refused operations as php-src's notices. */
    @Test void outputBufferFlags() throws IOException {
        fixture("w5_krokb_ob_flags");
    }

    @Test void regexIterator() throws IOException {
        fixture("w5_krokb_regex_iterator");
    }

    /** php-cli's defaults (session.* since W5-7 loads ext/session); a setting of none at all is false. */
    @Test void iniDefaultsAndUnknownSettings() {
        String out = run("ini.php", """
                <?php
                foreach (['default_mimetype', 'disable_functions', 'upload_tmp_dir', 'log_errors', 'error_log',
                    'error_prepend_string', 'error_append_string', 'mbstring.func_overload', 'session.save_path',
                    'no.such.setting'] as $n) {
                    echo $n, ' '; var_dump(ini_get($n));
                }
                var_dump(ini_set('mbstring.func_overload', '1'), ini_set('error_log', '/tmp/x.log'), ini_get('error_log'),
                    ini_set('log_errors', '0'), ini_get('log_errors'));
                """);
        assertEquals("""
                default_mimetype string(9) "text/html"
                disable_functions string(0) ""
                upload_tmp_dir string(0) ""
                log_errors string(1) "0"
                error_log string(0) ""
                error_prepend_string string(0) ""
                error_append_string string(0) ""
                mbstring.func_overload bool(false)
                session.save_path string(0) ""
                no.such.setting bool(false)
                bool(false)
                string(0) ""
                string(10) "/tmp/x.log"
                string(1) "0"
                string(1) "0"
                """, out);
        // logging errors to error_log is not modelled: B1 stops rather than print what PHP would log
        assertTrue(declined("log.php", "<?php ini_set('log_errors', 'On');").contains("log_errors"));
    }

    /**
     * B1-09: functions shaped as WordPress's largest (default-filters.php's thousand add_filter calls, an icon
     * manifest's array of thousands of strings, script-loader's arrays of computed items) stay under 2,000 constant
     * pool entries with their string literals pooled and their array literals packed, and run as PHP does.
     */
    @Test void largeLiteralFunctionsStayUnderTheConstantPoolLimit() {
        StringBuilder calls = new StringBuilder("<?php\n$GLOBALS['n'] = 0;\nfunction add_filter($h, $f) { $GLOBALS['n'] += strlen($h) + strlen($f); }\n");
        StringBuilder manifest = new StringBuilder("$m = [\n");
        StringBuilder computed = new StringBuilder("$v = 'v';\n$c = [\n");
        long expectedN = 0;
        for (int i = 0; i < 1500; i++) {
            calls.append("add_filter('hook_").append(i).append("', 'callback_").append(i).append("');\n");
            expectedN += ("hook_" + i).length() + ("callback_" + i).length();
            manifest.append("  'icon-").append(i).append("' => ['label' => 'Icon ").append(i).append("', 'file' => 'icons/").append(i).append(".svg'],\n");
            computed.append("  'item-").append(i).append("' => ['src' => $v . '").append(i).append("', 'deps' => ['dep-").append(i).append("', $v]],\n");
        }
        String source = calls + manifest.toString() + "];\n" + computed + "];\n"
                + "echo $GLOBALS['n'], ' ', count($m), ' ', $m['icon-1499']['file'], ' ', count($c), ' ', $c['item-1499']['src'], ' ', $c['item-7']['deps'][0], \"\\n\";\n";
        assertEquals(expectedN + " 1500 icons/1499.svg 1500 v1499 dep-7\n", run("large.php", source));
        var main = PhpIrLowerer.lowerB1File("large.php", source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false)
                .functions().getFirst();
        var emission = B1ClassFileEmitter.measured(B1CfgLowerer.lower(main), 7500);
        int pool = ClassFile.of().parse(emission.bytes()).constantPool().size();
        assertTrue(pool < 2_000, "constant pool " + pool);
        assertTrue(pooled(emission.bytes()), "string literals pooled");
        assertTrue(emission.maxCode() <= 7500);
    }

    /** Whether the class loads its string literals from the pooled table (the "texts" condy). */
    private static boolean pooled(byte[] bytes) {
        for (PoolEntry entry : ClassFile.of().parse(bytes).constantPool()) {
            if (entry instanceof Utf8Entry utf8 && utf8.equalsString("texts")) return true;
        }
        return false;
    }

    /** A small function keeps one condy per literal (the JIT folds them): pooling starts past TEXT_POOL_CP. */
    @Test void smallFunctionsDoNotPool() {
        var small = PhpIrLowerer.lowerB1File("s.php", "<?php echo 'a', 'b', ['x' => 'y']['x'];".getBytes(StandardCharsets.UTF_8),
                f -> false, c -> false).functions().getFirst();
        var emission = B1ClassFileEmitter.measured(B1CfgLowerer.lower(small), 7500);
        assertFalse(pooled(emission.bytes()));
    }

    /** Namespaced unmodeled engine constants (dom\*) decline cleanly at both lowering and runtime. */
    @Test void namespacedUnmodeledDomConstantDeclines() {
        assertThrows(PhpIrLowerer.UnsupportedIr.class, () ->
                PhpIrLowerer.lowerB1File("dom.php", "<?php echo \\Dom\\HTML_NO_DEFAULT_NS;".getBytes(StandardCharsets.UTF_8),
                        f -> false, c -> false));
        declined("dom_ns.php", "<?php namespace Dom; echo HTML_NO_DEFAULT_NS;");
    }

    /** RegexIterator::accept() on an invalid/empty inner iterator returns false without mutating current(). */
    @Test void regexIteratorAcceptOnInvalidInnerReturnsFalse() {
        String out = run("regex_empty.php", """
                <?php
                $it = new RegexIterator(new ArrayIterator([]), '/.*/', RegexIterator::GET_MATCH);
                $it->rewind();
                var_dump($it->accept(), $it->current());
                """);
        assertEquals("bool(false)\nNULL\n", out);
    }
}
