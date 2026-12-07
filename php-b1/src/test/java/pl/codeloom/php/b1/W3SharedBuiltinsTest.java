package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Builtin;
import pl.codeloom.php.b1.runtime.B1BuiltinRegistry;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W3-3: the builtins B1 shares with Truffle PHP through pl.codeloom.php.core. The registry's metadata
 * is php-src's (arity.txt, params.txt); the fixtures print PHP 8.5.13's output (src/test/resources/b1/w3_3_*.stdout,
 * from the reference container); two requests never see each other's builtin state; the core is Truffle-free and
 * lint-clean.
 */
class W3SharedBuiltinsTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    /** Runs a script at B1's language level (B1BatchMain --extended), shutting the request down. */
    private static String run(String name, String source) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runScript(B1Compiler.compileB1(unit, ctx, 7500).entry());
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        assertFalse(ctx.builtinState().core().holdsNative(), name + ": shutdown frees the PCRE2 engine");
        return out.toString(StandardCharsets.UTF_8);
    }

    /** A fixture under the path its .stdout names in diagnostics (the reference container's, as verify-b1-standalone). */
    private static void fixture(String name) throws IOException {
        String source = Files.readString(FIXTURES.resolve(name + ".php"));
        String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
        assertEquals(expected, run("/fixtures/" + name + ".php", source), name);
    }

    /** Compiles a script into a request at B1's language level; its entry runs without shutting the request down. */
    private static B1Callable script(B1RequestContext ctx, String name, String source) {
        return B1Compiler.compileB1(PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8),
                f -> false, c -> false), ctx, 7500).entry();
    }

    private static void runEntry(B1RequestContext ctx, B1Callable entry) {
        B1Object.release(ctx, entry.invoke0(ctx, null));
    }

    // ---------------------------------------------------------------- fixtures (byte-identical to PHP 8.5.13)

    @Test void pcreMatchesPhp() throws IOException { fixture("w3_3_pcre"); }

    @Test void jsonMatchesPhp() throws IOException { fixture("w3_3_json"); }

    @Test void stringsHtmlMbSprintfArraysAndOutputMatchPhp() throws IOException { fixture("w3_3_strings"); }

    /**
     * W3-3a's audit fixes against PHP 8.5.13: ob_* handlers that throw, fail or return what isn't a string (their
     * callbacks released when their level goes), ob_start() with chunk_size by name, callbacks that clear the
     * variables their callable or arguments came from (preg_replace_callback(_array), array_walk), usort's retried
     * comparison returning an object, partial results released when an element's conversion throws, str_replace over
     * mixed subjects, range()'s steps, extension_loaded('mbstring'), mb_internal_encoding('ASCII'), is_a('Closure'),
     * and a shutdown whose handler sees the globals and statics and leaves an object that is never destructed.
     * Neon round 2: [&$obj, 'method'] and &C::$cb callbacks whose call drops their object (destructed and freed
     * there, the later calls still reaching it; call_user_func() holds it for the call), destructors that throw while
     * a builtin releases its callback or a handler's or callback's result (chained onto the pending exception, the
     * converted bytes kept), inputs whose __toString clears their variables or argument array, and array_keys()
     * skipping $filter_value by name. Neon round 3: callbacks whose object a later argument's __toString, a
     * deprecation's output handler or a collection drops or replaces (preg_replace_callback, array_filter,
     * ob_start, which checks its handler after chunk_size), a collection's pinned object keeping its scalars, a
     * typed property's reference outliving it, call_user_func_array() arguments whose conversion clears $args, and
     * counts whose old value's destructor throws.
     */
    @Test void auditFixesMatchPhp() throws IOException { fixture("w3_3_fixes"); }

    // ---------------------------------------------------------------- the registry

    @Test void registryCarriesPhpSrcSignatures() {
        Map<String, B1Builtin> table = B1BuiltinRegistry.table();
        B1Builtin match = table.get("preg_match");
        assertEquals(2, match.required);
        assertEquals(5, match.max);
        assertFalse(match.byRef(0));
        assertTrue(match.byRef(2), "&$matches");
        assertEquals("pattern", match.paramName(0));
        assertEquals("matches", match.paramName(2));
        assertTrue(table.get("preg_replace_callback").byRef(4), "&$count");
        assertTrue(table.get("str_replace").byRef(3), "&$count");
        assertTrue(table.get("sort").byRef(0));
        assertTrue(table.get("array_push").byRef(0));
        assertFalse(table.get("array_push").byRef(1), "the pushed values are by value");
        B1Builtin sprintf = table.get("sprintf");
        assertEquals(1, sprintf.required);
        assertEquals(Integer.MAX_VALUE, sprintf.max, "variadic");
        assertFalse(sprintf.byRef(5));
        B1Builtin decode = table.get("json_decode");
        assertEquals(1, decode.required);
        assertEquals(4, decode.max);
        assertEquals("associative", decode.paramName(1));
        assertEquals(0, table.get("preg_last_error").max);
        assertSame(B1BuiltinRegistry.builtin("preg_match"), match, "shared by every request");
    }

    @Test void registeredBuiltinsReadTheRegistry() {
        Set<String> names = new B1RequestContext(new ByteArrayOutputStream()).registeredBuiltins();
        assertEquals(B1BuiltinRegistry.names(), names);
        for (String name : List.of("preg_match", "preg_replace_callback_array", "preg_filter", "json_encode",
                "json_last_error_msg", "mb_substr", "htmlspecialchars", "html_entity_decode", "sprintf", "vprintf",
                "ob_start", "ob_get_clean", "usort", "array_walk",
                "date_default_timezone_set", "number_format", "version_compare", "ctype_punct")) {
            assertTrue(names.contains(name), name);
        }
        // the W3-3b floor (295 at W3-3a)
        assertTrue(names.size() >= 568, "B1 links " + names.size() + " builtins");
        for (String name : names) {
            B1Builtin fn = B1BuiltinRegistry.builtin(name);
            assertEquals(name, fn.name, "folded names");
            assertTrue(fn.required <= fn.max, name);
        }
    }

    @Test void intrinsicTagsAreExactlyTheEmittersDirectBindings() {
        var tagged = new TreeSet<String>();
        for (var entry : B1BuiltinRegistry.table().entrySet())
            if (entry.getValue().intrinsic == B1BuiltinRegistry.INTRINSIC) tagged.add(entry.getKey());
        assertEquals(new TreeSet<>(B1Analysis.INTRINSICS.keySet()), tagged);
        for (var entry : B1Analysis.INTRINSICS.entrySet()) {
            B1Builtin fn = B1BuiltinRegistry.builtin(entry.getKey());
            assertTrue(fn.required <= entry.getValue()[0] && entry.getValue()[0] <= fn.max, entry.getKey());
            assertEquals(entry.getValue()[1] == 1, fn.byRef(0), entry.getKey() + " by-reference first argument");
        }
    }

    @Test void arityErrorsUsePhpSrcMessages() {
        String out = run("arity.php", """
                <?php
                try { preg_match('/a/'); } catch (ArgumentCountError $e) { echo $e->getMessage(), "\\n"; }
                try { json_encode(); } catch (ArgumentCountError $e) { echo $e->getMessage(), "\\n"; }
                try { strlen('a', 'b'); } catch (ArgumentCountError $e) { echo $e->getMessage(), "\\n"; }
                try { str_repeat('x', -1); } catch (ValueError $e) { echo $e->getMessage(), "\\n"; }
                try { preg_match([], 'a'); } catch (TypeError $e) { echo $e->getMessage(), "\\n"; }
                """);
        assertEquals("""
                preg_match() expects at least 2 arguments, 1 given
                json_encode() expects at least 1 argument, 0 given
                strlen() expects exactly 1 argument, 2 given
                str_repeat(): Argument #2 ($times) must be greater than or equal to 0
                preg_match(): Argument #1 ($pattern) must be of type string, array given
                """, out);
    }

    /** Found by the W3-3 batch: B1Bytes' one-byte cache turned bytes 0..9 into the digits "0".."9". */
    @Test void singleByteStringsKeepTheirByteAndArraysKeepTheirSizeLimit() {
        String out = run("limits.php", """
                <?php
                try { range(0, PHP_INT_MAX); } catch (ValueError $e) { echo $e->getMessage(), "\\n"; }
                try { range(PHP_INT_MIN, 0); } catch (ValueError $e) { echo $e->getMessage(), "\\n"; }
                try { array_pad([], PHP_INT_MIN, 0); } catch (ValueError $e) { echo $e->getMessage(), "\\n"; }
                echo count(array_pad([], -3, 0)), ' ', bin2hex(sprintf("\\t%s", '')), ' ', bin2hex(chr(0)), ' ',
                    bin2hex(chr(48)), ' ', bin2hex(chr(57)), "\\n";
                """);
        assertEquals("""
                The supplied range exceeds the maximum array size by 9223372035781033984 elements: start=0, end=9223372036854775807, step=1. Calculated size: 9223372036854775807. Maximum size: 1073741824.
                The supplied range exceeds the maximum array size by 9223372035781033985 elements: start=-9223372036854775808, end=0, step=1. Calculated size: 9223372036854775808. Maximum size: 1073741824.
                array_pad(): Argument #2 ($length) must not exceed the maximum allowed array size
                3 09 00 30 39
                """, out);
    }

    /** A prepend renumbers the keys under a by-reference foreach: B1 declines it rather than iterate inexactly. */
    @Test void prependUnderByReferenceForeachIsDeclined() {
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        var unit = PhpIrLowerer.lowerB1File("foreach.php", """
                <?php
                $a = [1, 2, 3];
                foreach ($a as &$v) { if ($v == 2) array_unshift($a, 0, 0); }
                """.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        B1Callable entry = B1Compiler.compileB1(unit, ctx, 7500).entry();
        var declined = assertThrows(B1RequestContext.Unsupported.class, () -> ctx.runScript(entry));
        assertTrue(declined.getMessage().contains("structural changes behind a by-reference foreach"), declined.getMessage());
    }

    /** A script B1 declines: the request still shuts down cleanly (every object destructed, no root, no native memory). */
    private static String declined(String name, String source) {
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Callable entry = script(ctx, name, source);
        var declined = assertThrows(B1RequestContext.Unsupported.class, () -> ctx.runScript(entry), name);
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        assertFalse(ctx.builtinState().core().holdsNative(), name);
        return declined.getMessage();
    }

    /**
     * Starting, flushing, cleaning or ending a buffer from a running handler is PHP's fatal "Cannot use output
     * buffering in output buffering display handlers" (php_output_lock_error, every buffer discarded). B1 has no
     * fatal errors and declines, before anything changes: no IndexOutOfBounds, double release or recursion, and the
     * handler's object is still released.
     */
    @Test void outputBufferOperationsFromARunningHandlerAreDeclined() {
        for (String call : List.of("ob_end_clean()", "ob_end_flush()", "ob_get_clean()", "ob_get_flush()",
                "ob_flush()", "ob_clean()", "ob_start()")) {
            String message = declined("lock.php", """
                    <?php
                    class H { function __destruct() { echo "[H]"; } function cb($s) { %s; return $s; } }
                    ob_start([new H(), 'cb']);
                    echo 'buffered';
                    ob_end_flush();
                    """.formatted(call));
            String function = call.substring(0, call.indexOf('('));
            assertTrue(message.contains(function + "() while an output handler runs"), message);
        }
    }

    /**
     * A handler that runs at the request's shutdown has no PHP frame below it: a warning its result's conversion
     * raises (str_split's array) is "in Unknown on line 0", not a NullPointerException; as output from a running
     * handler it stops B1. With the warning masked, the result is PHP's "Array".
     */
    @Test void aShutdownHandlerWithoutAFrameDeclinesItsWarningAndMasksIt() {
        String message = declined("split.php", "<?php ob_start('str_split'); echo 'data';");
        assertTrue(message.contains("output from an output buffer's handler"), message);
        // 30717: E_ALL & ~E_WARNING (B1 lowers no ~ yet)
        assertEquals("Array", run("masked.php", "<?php error_reporting(30717); ob_start('str_split'); echo 'data';"));
    }

    /** B1 is a php-cli built without the reference's extensions it registers nothing of: not loaded, as there. */
    @Test void unmodeledExtensionsAreNotLoaded() {
        for (String name : List.of("iconv", "Zend OPcache", "fileinfo", "gd")) {
            assertEquals("bool(false)\nbool(false)\n", run("ext.php",
                    "<?php var_dump(extension_loaded('" + name + "'), phpversion('" + name + "'));"), name);
        }
        // W5-7: the web production pack loads zlib, openssl and session (bundled: their version is PHP's)
        for (String name : List.of("openssl", "session", "zlib")) {
            assertEquals("bool(true)\nbool(true)\n", run("ext.php",
                    "<?php var_dump(extension_loaded('" + name + "'), phpversion('" + name + "') === PHP_VERSION);"), name);
        }
        // mysqli's driver is mysqlnd (mysqli_get_client_info() names it), whose version is its client info
        assertEquals("bool(true)\nbool(true)\n", run("mysqlnd.php",
                "<?php var_dump(extension_loaded('MySQLnd'), phpversion('mysqlnd') === mysqli_get_client_info());"));
    }

    /** implode()'s frameless entry under strict_types names "string"; join() (no frameless entry) names array|string. */
    @Test void strictImplodeNamesTheFramelessType() {
        String out = run("strict.php", """
                <?php
                declare(strict_types=1);
                foreach ([fn() => implode(1, []), fn() => implode(null, ['a']), fn() => join(true, [])] as $f) {
                    try { var_dump($f()); } catch (TypeError $e) { echo $e->getMessage(), "\\n"; }
                }
                """);
        assertEquals("""
                implode(): Argument #1 ($separator) must be of type string, int given
                implode(): Argument #1 ($separator) must be of type string, null given
                join(): Argument #1 ($separator) must be of type array|string, true given
                """, out);
    }

    // ---------------------------------------------------------------- Neon round 3 (PHP 8.5.13's output)

    /**
     * preg_replace_callback() checks its callback (zend_fcall_info_cache) and pins the object it binds in the same
     * step, before the subject's __toString: dropping or replacing that object's variable there (or clearing the
     * array call_user_func_array() took the arguments from) destructs it there, and the calls still reach that
     * object, not null nor the replacement. No object id is handed out twice.
     */
    @Test void aCallbackPinsItsObjectWhenCheckedBeforeTheSubjectsToString() {
        assertEquals("""
                [destruct cleared]<Recv cleared 7>X<Recv cleared 7> 3/3
                [destruct replaced]<Recv replaced 7>X<Recv replaced 7> 3/3
                [destruct other][destruct cufa]<Recv cufa 7>X<Recv cufa 7> 3/3
                """, run("/t/receiver.php", """
                <?php
                class Recv {
                    public $name; public $n = 7;
                    function __construct($name) { $this->name = $name; }
                    function __destruct() { echo "[destruct {$this->name}]"; }
                    function m($m) { return "<" . ($this instanceof Recv ? "Recv" : "other") . " {$this->name} {$this->n}>"; }
                }
                class Other { function __destruct() { echo "[destruct other]"; } function m($m) { return "<Other>"; } }
                class Subject {
                    public $mode; function __construct($mode) { $this->mode = $mode; }
                    function __toString(): string {
                        global $obj, $args;
                        if ($this->mode == 'null') $obj = null; elseif ($this->mode == 'other') $obj = new Other(); else { $args = null; $obj = null; }
                        return 'aXa';
                    }
                }
                function ids() { $a = new stdClass; $b = new stdClass; $c = new stdClass; return count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])) . "/3"; }
                $obj = new Recv("cleared");
                echo preg_replace_callback('/a/', [&$obj, 'm'], new Subject('null')), " ", ids(), "\\n";
                $obj = new Recv("replaced");
                echo preg_replace_callback('/a/', [&$obj, 'm'], new Subject('other')), " ", ids(), "\\n";
                $obj = null;
                $obj = new Recv("cufa");
                $args = ['/a/', [&$obj, 'm'], new Subject('args')];
                echo call_user_func_array('preg_replace_callback', $args), " ", ids(), "\\n";
                """));
    }

    /**
     * ob_start()'s handler is a plain value ("|zll") until php_output_handler_create_user checks it, after
     * chunk_size and flags: a chunked buffer's handler that chunk_size's deprecation runs, and that drops or
     * replaces the object, decides what is checked. An invalid handler warns with zend_is_callable's reason and no
     * buffer starts (false), it is no TypeError.
     */
    @Test void obStartChecksItsHandlerAfterChunkSizeAndFlags() {
        assertEquals("""

                Deprecated: ob_start(): Passing null to parameter #2 ($chunk_size) of type int is deprecated in /t/ob.php on line 9

                Warning: ob_start(): first array member is not a valid class name or object in /t/ob.php on line 9

                Notice: ob_start(): Failed to create buffer in /t/ob.php on line 9
                body false destruct handler null

                Deprecated: ob_start(): Passing null to parameter #2 ($chunk_size) of type int is deprecated in /t/ob.php on line 9
                <Other:body> true destruct handler other,destruct other

                Warning: ob_start(): function "nope" not found or invalid function name in /t/ob.php on line 17

                Notice: ob_start(): Failed to create buffer in /t/ob.php on line 17
                bool(false)
                int(0)
                """, run("/t/ob.php", """
                <?php
                class Logged { public static $log = []; }
                class Handler { public $name; function __construct($name) { $this->name = $name; } function __destruct() { Logged::$log[] = "destruct {$this->name}"; } function ob($buffer, $phase) { return "<{$this->name}:$buffer>"; } }
                class Other { function __destruct() { Logged::$log[] = "destruct other"; } function ob($buffer, $phase) { return "<Other:$buffer>"; } }
                function chunk($buffer, $phase) { global $obj, $mode; if ($mode == 'null') $obj = null; elseif ($obj instanceof Handler) $obj = new Other(); return $buffer; }
                foreach (['null', 'other'] as $mode) {
                    ob_start('chunk', 1);
                    $obj = new Handler("handler $mode");
                    $started = ob_start([&$obj, 'ob'], null);
                    echo "body";
                    if ($started) ob_end_flush();
                    ob_end_flush();
                    $obj = null;
                    echo " ", var_export($started, true), " ", implode(",", Logged::$log), "\\n";
                    Logged::$log = [];
                }
                var_dump(ob_start('nope'), ob_get_level());
                """));
    }

    /**
     * call_user_func_array('ob_start', $args) whose chunk_size deprecation runs a chunked buffer's handler that
     * clears $args: ob_start holds its handler from the start, as php-src's frame holds the copied arguments, so the
     * invokable object or the [object, method] array it checks afterwards is still there; it is destructed once its
     * level ends, and no object id is handed out twice.
     */
    @Test void obStartHoldsAHandlerWhoseArgumentArrayItsDeprecationClears() {
        assertEquals("""

                Deprecated: ob_start(): Passing null to parameter #2 ($chunk_size) of type int is deprecated in /t/ob.php on line 10
                <inv:body> true destruct inv ids=3/3

                Deprecated: ob_start(): Passing null to parameter #2 ($chunk_size) of type int is deprecated in /t/ob.php on line 10
                <pair:body> true destruct pair ids=3/3
                """, run("/t/ob.php", """
                <?php
                class Logged { public static $log = []; }
                class Inv { public $name; function __construct($name) { $this->name = $name; } function __destruct() { Logged::$log[] = "destruct {$this->name}"; } function __invoke($buffer, $phase) { return "<{$this->name}:$buffer>"; } }
                class Handler { public $name; function __construct($name) { $this->name = $name; } function __destruct() { Logged::$log[] = "destruct {$this->name}"; } function ob($buffer, $phase) { return "<{$this->name}:$buffer>"; } }
                function chunk($buffer, $phase) { global $args; $args = null; return $buffer; }
                function ids() { $a = new stdClass; $b = new stdClass; $c = new stdClass; return count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])) . "/3"; }
                foreach (['inv', 'pair'] as $mode) {
                    ob_start('chunk', 1);
                    if ($mode == 'inv') $args = [new Inv("inv"), null]; else $args = [[new Handler("pair"), 'ob'], null];
                    $started = call_user_func_array('ob_start', $args);
                    echo "body";
                    if ($started) ob_end_flush();
                    ob_end_flush();
                    echo " ", var_export($started, true), " ", implode(",", Logged::$log), " ids=", ids(), "\\n";
                    Logged::$log = [];
                }
                """));
    }

    /**
     * gc_collect_cycles() in a callback whose object is garbage by then (a self-reference, its variable cleared):
     * the object is destructed, but a pinned one keeps its scalars for the builtin's later calls, as its freed memory
     * does in php-src; it is freed once.
     */
    @Test void aCollectionKeepsTheScalarsOfAPinnedObject() {
        assertEquals("[dtor Cyc5]C51C52\n3/3\n", run("/t/cycle.php", """
                <?php
                class Cyc5 {
                    public $self; public $n = 'C5';
                    function m($m) { global $cyc; $cyc = null; gc_collect_cycles(); return $this->n . $m[0]; }
                    function __destruct() { echo "[dtor Cyc5]"; }
                }
                $cyc = new Cyc5;
                $cyc->self = $cyc;
                echo preg_replace_callback('/\\d/', [&$cyc, 'm'], '12'), "\\n";
                $a = new stdClass; $b = new stdClass; $c = new stdClass;
                echo count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])), "/3\\n";
                """));
    }

    /**
     * The same collection with a typed property, which B1 keeps in a reference slot: the collector leaves that
     * reference to the pinned object (it is not cleared with the garbage), so the later call reads 'C5' as PHP's does.
     */
    @Test void aCollectionKeepsATypedPropertyOfAPinnedObject() {
        assertEquals("[dtor Cyc5T]C51C52\n3/3\n", run("/t/cycle.php", """
                <?php
                class Cyc5T {
                    public $self; public string $n = 'C5';
                    function m($m) { global $cyc; $cyc = null; gc_collect_cycles(); return $this->n . $m[0]; }
                    function __destruct() { echo "[dtor Cyc5T]"; }
                }
                $cyc = new Cyc5T;
                $cyc->self = $cyc;
                echo preg_replace_callback('/\\d/', [&$cyc, 'm'], '12'), "\\n";
                $a = new stdClass; $b = new stdClass; $c = new stdClass;
                echo count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])), "/3\\n";
                """));
    }

    /**
     * A once referenced property's reference is a root of its own (unset($r) dropped its count), so the collector
     * meets it before its object: it is still kept, whatever the order. B1-specific: php-src frees the reference
     * with the garbage and the later call reads reused memory (PHP 8.5.13 prints "R5112"), so B1's model, the kept
     * value, is the expectation.
     */
    @Test void aCollectionKeepsAReferenceRootedBeforeItsPinnedObject() {
        assertEquals("[dtor Cyc5R]R51R52\n3/3\n", run("/t/cycref.php", """
                <?php
                class Cyc5R {
                    public $self; public $n = 'R5';
                    function m($m) { global $cyc; $cyc = null; gc_collect_cycles(); return $this->n . $m[0]; }
                    function __destruct() { echo "[dtor Cyc5R]"; }
                }
                $cyc = new Cyc5R;
                $cyc->self = $cyc;
                $r = &$cyc->n;
                unset($r);
                echo preg_replace_callback('/\\d/', [&$cyc, 'm'], '12'), "\\n";
                $a = new stdClass; $b = new stdClass; $c = new stdClass;
                echo count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])), "/3\\n";
                """));
    }

    /**
     * A typed property's reference outlives the object a callback's call drops (pinned, its scalars kept): the
     * property's type no longer binds it (zend_object_std_dtor's ZEND_REF_DEL_TYPE_SOURCE), and the kept property
     * reads what was assigned through it.
     */
    @Test void aTypedReferenceIsUntypedOnceItsPinnedObjectIsDropped() {
        assertEquals("[dtor]['not-an-int']\nstring(10) \"not-an-int\"\n", run("/t/typed.php", """
                <?php
                class Typed {
                    public int $n = 5; public $name = "typed";
                    function m($m) { global $obj, $r; $obj = null; $r = "not-an-int"; return "[" . var_export($this->n, true) . "]"; }
                    function __destruct() { echo "[dtor]"; }
                }
                $obj = new Typed;
                $r = &$obj->n;
                try { echo preg_replace_callback('/a/', [&$obj, 'm'], 'a'), "\\n"; } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\\n"; }
                var_dump($r);
                """));
    }

    /**
     * call_user_func_array() whose argument's or element's __toString clears $args: the builtins hold their
     * arguments from the start, as php-src's frame holds the ones SEND_ARRAY copied, and a string parameter lets an
     * object go once converted (zend_parse_arg_str_weak's OBJ_RELEASE), as a user function's coercion does; the
     * others go when the call ends. The array itself is not held (php-src doesn't hold it either).
     */
    @Test void callUserFuncArrayArgumentsOutliveAConversionThatClearsTheirArray() {
        assertEquals("""
                [destruct subject][destruct search][destruct replace]1
                [destruct string][destruct pair]<pair>
                [destruct subject][destruct replacement]<replacement>
                [destruct pattern][destruct grep]{"1":"k"}
                [destruct first][destruct second]k,<second>
                [destruct element][destruct other]["K","<other>"]
                [destruct param]in f [destruct b][destruct c]k|b|c
                """, run("/t/cufa.php", """
                <?php
                class Clearer {
                    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
                    function __toString(): string { global $args; $args = null; return "k"; }
                }
                class Item { public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; } function __toString(): string { return "<{$this->name}>"; } }
                class Pattern { function __destruct() { echo "[destruct pattern]"; } function __toString(): string { global $args; $args = null; return "/k/"; } }
                function f(string $a, $b, $c) { echo "in f "; return "$a|" . $b->name . "|" . $c->name; }
                $args = [['k', new Item("search")], ['1', new Item("replace")], new Clearer("subject")];
                echo call_user_func_array('str_replace', $args), "\\n";
                $args = [new Clearer("string"), ['k' => new Item("pair")]];
                echo call_user_func_array('strtr', $args), "\\n";
                $args = [['/k/', '/b/'], [new Item("replacement"), 'B'], new Clearer("subject")];
                echo call_user_func_array('preg_replace', $args), "\\n";
                $args = [new Pattern, [new Item("grep"), 'k']];
                echo json_encode(call_user_func_array('preg_grep', $args)), "\\n";
                $args = [',', [new Clearer("first"), new Item("second")]];
                echo call_user_func_array('implode', $args), "\\n";
                $args = [['/k/' => fn($m) => 'K'], [new Clearer("element"), new Item("other")]];
                echo json_encode(call_user_func_array('preg_replace_callback_array', $args)), "\\n";
                $args = [new Clearer("param"), new Item("b"), new Item("c")];
                echo call_user_func_array('f', $args), "\\n";
                """));
    }

    /**
     * A direct str_replace() call (php-src's frameless one, B1's intrinsic) keeps only the caller's variables: an
     * object converted to a string is destructed as soon as a later argument's __toString clears its variable, and
     * temporaries go after the call.
     */
    @Test void aDirectStrReplaceLetsAConvertedObjectGoWithItsVariable() {
        assertEquals("""
                [str search][destruct search][str subject]x
                [destruct subject][str replace][destruct replace][str subject]k
                [destruct subject][str s][str t][destruct s][destruct t]x
                end
                """, run("/t/srtest.php", """
                <?php
                class Clr {
                    public $name; public $clears;
                    function __construct($name, $clears = '') { $this->name = $name; $this->clears = $clears; }
                    function __destruct() { echo "[destruct {$this->name}]"; }
                    function __toString(): string {
                        global $s, $r;
                        if ($this->clears == 's') $s = null; elseif ($this->clears == 'r') $r = null;
                        echo "[str {$this->name}]";
                        return "k";
                    }
                }
                $s = new Clr("search"); $t = new Clr("subject", "s");
                echo str_replace($s, 'x', $t), "\\n";
                $t = null;
                $r = new Clr("replace"); $t = new Clr("subject", "r");
                echo str_replace('k', $r, $t), "\\n";
                $t = null;
                echo str_replace(new Clr("s"), 'x', new Clr("t")), "\\n";
                echo "end\\n";
                """));
    }

    /**
     * array_map() whose pinned callback object, dropped by the first call, gets a property from the second whose
     * destructor throws when the pin is given up: the result built is released (its destructors run before the
     * catch), nothing is left to the request's end. B1-specific: php-src's second call writes into the freed object
     * (PHP 8.5.13 reuses its memory for the first Item).
     */
    @Test void arrayMapReleasesItsResultWhenUnpinningThrows() {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        runEntry(ctx, script(ctx, "/t/map.php", """
                <?php
                class Thrower { function __destruct() { throw new Exception("thrower"); } }
                class Item { public $n; function __construct($n) { $this->n = $n; } function __destruct() { echo "[item {$this->n}]"; } }
                class M {
                    public $x;
                    function m($v) { global $obj; if ($v == 1) $obj = null; else $this->x = new Thrower; return new Item($v); }
                    function __destruct() { echo "[dtor M]"; }
                }
                $obj = new M;
                try { $r = array_map([&$obj, 'm'], [1, 2]); echo " no throw ", count($r), "\\n"; } catch (Exception $e) { echo " caught ", $e->getMessage(), "\\n"; }
                echo "end\\n";
                """));
        assertEquals(0, ctx.liveDestructibleCount(), "the abandoned result's Items are destructed");
        assertEquals("[dtor M][item 1][item 2] caught thrower\nend\n", out.toString(StandardCharsets.UTF_8));
        ctx.shutdown();
    }

    /** A count whose old value's destructor throws: the count is stored, the throw goes on, the result is discarded. */
    @Test void aCountWhoseOldValueThrowsDiscardsTheResult() {
        assertEquals("""
                str_replace: count destructor 2 unset
                preg_replace: count destructor 2 unset
                preg_replace_callback: count destructor 2 unset
                preg_replace_callback_array: count destructor 2 unset
                """, run("/t/count.php", """
                <?php
                class Count { function __destruct() { throw new Exception("count destructor"); } }
                foreach (['str_replace', 'preg_replace', 'preg_replace_callback', 'preg_replace_callback_array'] as $name) {
                    $count = new Count;
                    try {
                        if ($name == 'str_replace') $r = str_replace('a', 'b', ['a', 'xa'], $count);
                        elseif ($name == 'preg_replace') $r = preg_replace('/a/', 'b', ['a', 'xa'], -1, $count);
                        elseif ($name == 'preg_replace_callback') $r = preg_replace_callback('/a/', fn($m) => 'b', ['a', 'xa'], -1, $count);
                        else $r = preg_replace_callback_array(['/a/' => fn($m) => 'b'], ['a', 'xa'], -1, $count);
                        echo "$name: no throw\\n";
                    } catch (Exception $e) { echo "$name: ", $e->getMessage(), " ", var_export($count, true), " ", isset($r) ? 'set' : 'unset', "\\n"; }
                    unset($r, $count, $e);
                }
                """));
    }

    /**
     * B1's automatic collection can start where php-src's never does: in usort()'s or array_walk()'s separation of
     * a shared array (the old copy's count drops, a possible root). A destructor it runs that drops the callback's
     * object finds that object pinned already: the calls still reach it (its $this, its scalars), and it is freed
     * once, so no object id is handed out twice. The loop's count that puts the collection's threshold at the
     * separation is searched for (B1-specific: PHP's output can't be the oracle here). Each kept object holds
     * itself, so its drop is a possible root, and so does the separated array (an array or object holding nothing
     * counted is not buffered, W5-5.2).
     */
    @Test void aCollectionInTheArraysSeparationFindsTheCallbacksObjectPinned() {
        String script = """
                <?php
                class D { public $self; function __destruct() { global $obj; $obj = null; echo "[D]"; } }
                class Cmp {
                    public $name = 'c';
                    function cmp($a, $b) { echo $this->name; return $a > $b ? 1 : ($a < $b ? -1 : 0); }
                    function walk(&$v, $k) { echo $this->name; $v[0] *= 10; }
                    function __destruct() { echo "[Cmp]"; }
                }
                $obj = new Cmp;
                $keep = [];
                for ($i = 0; $i < %d; $i++) { $o = new stdClass; $o->self = $o; $keep[] = $o; }
                $d = new D; $d->self = $d; $d = null;
                $three = 3;
                $arr = [[$three], [1], [2]];
                $copy = $arr;
                echo "sorting ";
                %s;
                echo " ", json_encode($arr), " ";
                $a = new stdClass; $b = new stdClass; $c = new stdClass;
                echo count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])), "/3\\n";
                """;
        for (var call : Map.of("usort($arr, [&$obj, 'cmp'])", "[[1],[2],[3]]", "array_walk($arr, [&$obj, 'walk'])", "[[30],[10],[20]]").entrySet()) {
            String inside = null;
            for (int n = 9_950; n < 10_050 && inside == null; n++) {
                String out = run("/t/separation.php", script.formatted(n, call.getKey()));
                if (out.startsWith("sorting [Cmp][D]")) inside = out;
            }
            assertEquals("sorting [Cmp][D]ccc " + call.getValue() + " 3/3\n", inside, call.getKey());
        }
    }

    // ---------------------------------------------------------------- request isolation

    /** Two requests interleaved on one thread: errors, the timezone and output buffers are each request's own. */
    @Test void twoRequestsKeepTheirOwnBuiltinState() {
        var outA = new ByteArrayOutputStream();
        var a = new B1RequestContext(outA);
        B1Callable first = B1Compiler.compileB1(PhpIrLowerer.lowerB1File("a1.php", """
                <?php
                json_decode('{');
                error_reporting(0);
                preg_match('/(/', 'x');
                error_reporting(E_ALL);
                date_default_timezone_set('Europe/Warsaw');
                mb_substitute_character(0x2A);
                ob_start();
                echo 'buffered in A';
                """.getBytes(StandardCharsets.UTF_8), f -> false, c -> false), a, 7500).entry();
        B1Object.release(a, first.invoke0(a, null));
        assertTrue(a.builtinState().core().holdsNative(), "A compiled a pattern");

        String b = run("b.php", """
                <?php
                echo json_last_error(), ' ', preg_last_error(), ' ', date_default_timezone_get(), ' ', ob_get_level(),
                    ' ', mb_substitute_character(), "\\n";
                json_decode('[1,');
                preg_match('/a/', 'a');
                date_default_timezone_set('America/New_York');
                echo json_last_error(), ' ', preg_last_error(), ' ', date_default_timezone_get(), "\\n";
                """);
        assertEquals("0 0 UTC 0 63\n4 0 America/New_York\n", b);

        B1Callable second = B1Compiler.compileB1(PhpIrLowerer.lowerB1File("a2.php", """
                <?php
                $level = ob_get_level();
                $buffered = ob_get_clean();
                echo json_last_error(), ' ', preg_last_error(), ' ', date_default_timezone_get(), ' ', $level, ' ',
                    $buffered, ' ', mb_substitute_character(), "\\n";
                """.getBytes(StandardCharsets.UTF_8), f -> false, c -> false), a, 7500).entry();
        a.runScript(second);
        assertFalse(a.builtinState().core().holdsNative(), "shutdown freed A's PCRE2 engine");
        assertEquals("4 1 Europe/Warsaw 1 buffered in A 42\n", outA.toString(StandardCharsets.UTF_8));
    }

    /**
     * Two requests on two threads, interleaved step by step for many rounds: each sets its own json_last_error(),
     * preg_last_error(), default timezone, mb_internal_encoding() and output buffer, then reads them back after the
     * other has set its own. Nothing crosses over.
     */
    @Test void concurrentRequestsOnTwoThreadsKeepTheirOwnBuiltinState() throws Exception {
        int rounds = 40;
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        String[][] steps = {
                {"""
                        <?php
                        json_decode('{');
                        error_reporting(0);
                        preg_match('/(/', 'x');
                        error_reporting(E_ALL);
                        date_default_timezone_set('Europe/Warsaw');
                        mb_internal_encoding('ASCII');
                        ob_start();
                        echo 'a-buffered';
                        """, """
                        <?php
                        $buffered = ob_get_clean();
                        echo json_last_error(), ' ', preg_last_error(), ' ', date_default_timezone_get(), ' ',
                            mb_internal_encoding(), ' ', mb_strlen("\\xc3\\xa9"), ' ', ob_get_level(), ' ', $buffered, "\\n";
                        """},
                {"""
                        <?php
                        json_decode("\\"\\xB1\\"");
                        preg_match('/a/u', "\\xff");
                        date_default_timezone_set('America/New_York');
                        mb_internal_encoding('UTF-8');
                        ob_start(fn($s) => strtoupper($s));
                        echo 'b-buffered';
                        """, """
                        <?php
                        $state = json_last_error() . ' ' . preg_last_error() . ' ' . date_default_timezone_get() . ' '
                            . mb_internal_encoding() . ' ' . mb_strlen("\\xc3\\xa9") . ' ' . ob_get_level();
                        ob_end_flush();
                        echo ' ', $state, "\\n";
                        """}};
        String[] expected = {"4 1 Europe/Warsaw ASCII 2 0 a-buffered\n", "B-BUFFERED 5 4 America/New_York UTF-8 1 1\n"};
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var runs = new ArrayList<java.util.concurrent.Future<String>>();
            for (int t = 0; t < 2; t++) {
                String[] own = steps[t];
                runs.add(workers.submit(() -> {
                    var out = new ByteArrayOutputStream();
                    var ctx = new B1RequestContext(out);
                    B1Callable set = script(ctx, "set.php", own[0]), read = script(ctx, "read.php", own[1]);
                    for (int round = 0; round < rounds; round++) {
                        runEntry(ctx, set);
                        barrier.await();
                        runEntry(ctx, read);
                        barrier.await();
                    }
                    ctx.shutdown();
                    assertEquals(0, ctx.liveDestructibleCount());
                    assertFalse(ctx.builtinState().core().holdsNative());
                    return out.toString(StandardCharsets.UTF_8);
                }));
            }
            for (int t = 0; t < 2; t++) assertEquals(expected[t].repeat(rounds), runs.get(t).get(), "request " + t);
        }
    }

    /**
     * B1Snapshot: a request restored from a snapshot starts from the seed's builtin settings, whatever the request
     * before it set (json_last_error(), preg_last_error(), the timezone, mbstring's settings, error_reporting(),
     * http_response_code(), ini_set(), headers_sent()); an output buffer it left open is
     * flushed into its own output first.
     */
    @Test void restoreFromStartsEachRequestFromTheSnapshotsBuiltinState() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", """
                <?php
                date_default_timezone_set('Europe/Paris');
                error_reporting(22527); // E_ALL & ~E_DEPRECATED (B1 lowers no ~ yet)
                ini_set('html_errors', '1');
                $config = ['site' => 'seeded'];
                """));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable mutate = script(ctx, "mutate.php", """
                <?php
                http_response_code(404);
                json_decode('{');
                error_reporting(0);
                preg_match('/(/', 'x');
                error_reporting(E_ALL);
                date_default_timezone_set('Asia/Tokyo');
                mb_internal_encoding('ASCII');
                mb_substitute_character(0x2A);
                ini_set('html_errors', '0');
                ini_set('memory_limit', '512M');
                echo 'request one;';
                ob_start();
                echo ' left open;';
                """);
        // one string, read before anything is written (headers_sent() is among it)
        B1Callable report = script(ctx, "report.php", """
                <?php
                $state = json_last_error() . ' ' . preg_last_error() . ' ' . date_default_timezone_get() . ' '
                    . mb_internal_encoding() . ' ' . mb_substitute_character() . ' ' . error_reporting() . ' '
                    . var_export(http_response_code(), true) . ' ' . ini_get('html_errors') . ' '
                    . ini_get('memory_limit') . ' ' . var_export(headers_sent(), true) . ' ' . ob_get_level() . ' '
                    . $config['site'] . "\\n";
                echo $state;
                """);
        // mutate runs first in its request: http_response_code() can set the code only before output starts
        // (SG(headers_sent)), and a restored request starts with no output, whatever the one before printed
        for (int round = 0; round < 3; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, mutate);
            runEntry(ctx, report);
            ctx.restoreFrom(snapshot);
            runEntry(ctx, report);
        }
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        String fresh = "0 0 Europe/Paris UTF-8 63 22527 false 1 128M false 0 seeded\n";
        String changed = "4 1 Asia/Tokyo ASCII 42 30719 404 0 512M true 1 seeded\n";
        // the second report of a round went into the buffer request one left open, flushed by the next restore
        assertEquals(("request one; left open;" + changed + fresh).repeat(3), out.toString(StandardCharsets.UTF_8));
    }

    /**
     * restoreFrom() ends the request that ran against its own data before it publishes the snapshot's, as
     * php_request_shutdown does: that request's destructors run with its globals there (their output goes into the
     * buffer it left open), then the buffer's handler, which still sees them. What either writes to a global stays
     * that request's; an object the handler leaves in one is never destructed. The next request starts from the
     * snapshot's globals.
     */
    @Test void restoreFromEndsTheRequestThatRanBeforePublishingTheSnapshot() {
        var seed = new B1RequestContext(java.io.OutputStream.nullOutputStream());
        runEntry(seed, script(seed, "seed.php", """
                <?php
                $config = ['site' => 'seeded'];
                """));
        var snapshot = seed.freezePureData();
        seed.shutdown();

        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        B1Callable leave = script(ctx, "leave.php", """
                <?php
                class Poisoner {
                    function __destruct() { global $config; echo '[destructor saw ', $config['site'], ']'; $config['site'] = 'destructor'; }
                }
                class Made { function __destruct() { echo '[made destructed]'; } }
                $poisoner = new Poisoner();
                $config['site'] = 'request one';
                ob_start(function ($buffer) {
                    global $config, $made;
                    $seen = $config['site'];
                    $config['site'] = 'handler';
                    $made = new Made();
                    return $buffer . '[handler saw ' . $seen . ']';
                });
                echo 'left open;';
                """);
        B1Callable report = script(ctx, "report.php", """
                <?php
                echo $config['site'], ' ', ob_get_level(), ' ', isset($poisoner) ? 'poisoner' : 'none', ' ',
                    isset($made) ? 'made' : 'none', "\\n";
                """);
        for (int round = 0; round < 2; round++) {
            ctx.restoreFrom(snapshot);
            runEntry(ctx, report);
            runEntry(ctx, leave);
        }
        ctx.restoreFrom(snapshot);
        runEntry(ctx, report);
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        String fresh = "seeded 0 none none\n", ended = "left open;[destructor saw request one][handler saw destructor]";
        assertEquals((fresh + ended).repeat(2) + fresh, out.toString(StandardCharsets.UTF_8));
    }

    @Test void snapshotsRejectOpenOutputBuffers() {
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        runEntry(ctx, script(ctx, "open.php", "<?php ob_start(); echo 'x';"));
        assertThrows(IllegalArgumentException.class, ctx::freezePureData);
        ctx.shutdown();
    }

    @Test void outputBuffersOpenAtShutdownAreFlushedInOrder() {
        String out = run("ob.php", """
                <?php
                echo 'a';
                ob_start(fn($s) => '[' . $s . ']');
                echo 'b';
                ob_start();
                echo 'c';
                """);
        assertEquals("a[bc]", out);
    }

    // ---------------------------------------------------------------- the shared core is Truffle-free and lint-clean

    @Test void sharedCoreReferencesNoTruffleAndPassesB1Lint() throws Exception {
        var findings = new ArrayList<String>();
        int count = 0;
        for (String dir : List.of("core", "ffi", "b1/runtime")) {
            try (var root = B1LintTest.openClassRoot(dir.startsWith("b1/") ? B1Lint.class : pl.codeloom.php.core.Resources.class);
                 Stream<Path> files = Files.walk(root.root().resolve(dir))) {
                for (Path file : files.filter(f -> f.toString().endsWith(".class")).sorted().toList()) {
                    byte[] bytes = Files.readAllBytes(file);
                    String text = new String(bytes, StandardCharsets.ISO_8859_1);
                    boolean feature = file.getFileName().toString().startsWith("NativeCallsFeature");
                    if (!feature && (text.contains("com/oracle/truffle") || text.contains("org/graalvm")))
                        findings.add(file + " references Truffle or the GraalVM SDK");
                    if (!feature) findings.addAll(B1Lint.inspect(bytes, B1Lint.Kind.RUNTIME));
                    count++;
                }
            }
        }
        assertEquals(List.of(), findings);
        assertTrue(count > 100, count + " classes");
    }

    @Test void coreResourcesAreBundledNextToTheCore() throws IOException {
        for (String name : List.of("arity.txt", "params.txt", "named-params.txt", "html-tables.txt", "tz-tables.txt",
                "php-classes.txt")) {
            try (InputStream in = pl.codeloom.php.core.Resources.class.getResourceAsStream(name)) {
                assertNotNull(in, name);
            }
        }
    }
}
