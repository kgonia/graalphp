package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.CoreConstants;
import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.MbCore;
import pl.codeloom.php.core.PcreCore;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W5-7b: HFT-inspired pure-Java 25 CPU & allocation pass unit and stress tests covering:
 * 1. Flat value stack + pooled frame reuse + lazy B1Ref materialization (deep recursion, destructor re-entrancy,
 *    by-ref params, closures, eval/extract/compact/func_get_args/get_defined_vars, generators, fibers, worker reuse)
 * 2. PcreCore direct-mapped regex cache (>16 patterns), reusable Matcher, nested preg_replace_callback, ASCII/UTF-8/empty/large subjects
 * 3. Ascii SWAR + MbCore/B1MbBuiltins zero-copy 0/1-byte/full slices and UTF-8 boundary parity
 * 4. Precomputed B1Linkage kindFlags/ancestorTable/constTable, MethodSites flat method/slot tables, CoreConstants flat lookup
 * 5. DateTimeCore lazy clock, DateCore.State zone cache, DateParser lazy NO_ERRORS, DateFormat byte[] direct formatting
 * 6. B1Exception.trace cached TraceMeta + debug_backtrace options/limit, frozen class_uses/parents/implements + COW array union
 */
class W5SevenCpuPassTest {

    private static String runToEnd(Path script, B1CodeCache cache) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        if (cache != null) ctx.shareCode(cache);
        Object result = B1Compiler.runScript(ctx, script, 7500);
        B1Object.release(ctx, result);
        ctx.shutdown();
        assertEquals(0, ctx.exitStatus());
        assertEquals(0, ctx.liveDestructibleCount());
        assertEquals(0, ctx.gcRootCount());
        return out.toString(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- 1. Flat Value Stack & Frame Reuse

    @Test
    void flatValueStackDeepRecursionGrowthAndReentrancy(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("flat_stack_deep.php");
        Files.writeString(script, """
                <?php
                $log = [];
                class ReentrantDtor {
                    public string $id;
                    public int $depth;
                    public function __construct(string $id, int $depth) {
                        $this->id = $id;
                        $this->depth = $depth;
                    }
                    public function __destruct() {
                        global $log;
                        $log[] = $this->id;
                        if ($this->depth > 0) {
                            // Destructor runs during leave() and pushes deep frame-mode calls growing valueStack
                            $sum = grow_stack($this->depth);
                            $log[] = "re:$sum";
                        }
                    }
                }
                function grow_stack(int $n, ...$extra) {
                    // Use func_num_args/get_defined_vars to force frame-mode with locals + temps
                    $a = $n;
                    $b = $n * 2;
                    $c = null;
                    $d = "s$n";
                    $args = func_num_args();
                    if ($n <= 1) {
                        $vars = compact('a', 'b', 'c', 'd');
                        return $vars['a'] + $vars['b'] + ($vars['c'] === null ? 1 : 0) + $args;
                    }
                    return $a + grow_stack($n - 1, $d, $a + 1);
                }
                function unwind_with_dtor(int $depth, $extra1 = null) {
                    $obj = new ReentrantDtor("outer", $depth);
                    $localNull = null;
                    $defined = array_key_exists('localNull', get_defined_vars()) ? 'Y' : 'N';
                    $missing = array_key_exists('neverSet', get_defined_vars()) ? 'Y' : 'N';
                    $extraCount = func_num_args();
                    throw new RuntimeException("boom:$defined:$missing:$extraCount");
                }
                // Force > 32 pooled frames and > 256 valueStack slots
                $deep = grow_stack(50, 'x', 'y');
                $caught = '';
                try {
                    unwind_with_dtor(45, 'e1', 'e2', 'e3');
                } catch (RuntimeException $e) {
                    $caught = $e->getMessage();
                }
                echo "$deep|$caught|", implode(',', $log), "\\n";
                """);
        String out = runToEnd(script, new B1CodeCache());
        // grow_stack(50): sum(50..2) + (1 + 2 + 1 + 3) = 1274 + 7 = 1281
        // grow_stack(45): sum(45..2) + (1 + 2 + 1 + 3) = 1034 + 7 = 1041
        assertEquals("1281|boom:Y:N:4|outer,re:1041\n", out);
    }

    @Test
    void flatValueStackByRefClosuresEvalExtractGeneratorsAndFibers(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("flat_stack_features.php");
        Files.writeString(script, """
                <?php
                function mutate_ref(int &$target, int $delta) {
                    $extra = func_get_args();
                    $target += $delta;
                    return count($extra);
                }
                function closure_and_eval(int $seed) {
                    $x = $seed;
                    $y = $seed * 10;
                    $z = null;
                    $fn = function (int $add) use ($x, &$y) {
                        $y += $x + $add;
                        return $y;
                    };
                    $r1 = $fn(5);
                    eval('$y += 7; $ev = $z === null ? 1 : 0;');
                    $src = ['p' => 11, 'q' => 22];
                    extract($src, EXTR_REFS);
                    $p = 99;
                    $c = compact('x', 'y', 'ev', 'p', 'q');
                    return "$r1|{$c['y']}|{$c['ev']}|{$src['p']}|{$c['q']}";
                }
                function gen_sub(int $start): Generator {
                    yield $start;
                    yield $start + 1;
                }
                function gen_outer(int $n): Generator {
                    $acc = $n * 2;
                    yield 'a' => $acc;
                    yield from gen_sub($acc + 1);
                    return $acc + 10;
                }
                function fiber_worker(int $n) {
                    $a = $n + 1;
                    $from = Fiber::suspend($a);
                    $b = compact('a', 'from');
                    return $b['a'] + $b['from'];
                }
                $v = 10;
                $cnt = mutate_ref($v, 5, 'extra1', 'extra2');
                $ce = closure_and_eval(3);
                $g = gen_outer(4);
                $gVals = [];
                foreach ($g as $k => $gv) {
                    $gVals[] = "$k=$gv";
                }
                $gRet = $g->getReturn();
                $fib = new Fiber('fiber_worker');
                $s1 = $fib->start(20);
                $s2 = $fib->resume(100);
                $fRet = $fib->getReturn();
                echo "$v|$cnt|$ce|", implode(',', $gVals), "|$gRet|$s1|$fRet\\n";
                """);
        String expected = "15|4|38|45|1|99|22|a=8,0=9,1=10|18|21|121\n";
        B1CodeCache cache = new B1CodeCache();
        assertEquals(expected, runToEnd(script, cache));
        assertEquals(expected, runToEnd(script, cache));
    }

    @Test
    void flatValueStackWorkerMultiRequestReuseBalancedAndZeroLeaks(@TempDir Path dir) throws Exception {
        Path boot = dir.resolve("worker_boot.php");
        Files.writeString(boot, """
                <?php
                function work(int $n) {
                    $a = null;
                    $b = ['k' => $n];
                    $c = func_num_args();
                    if ($n > 1) return $n + work($n - 1, $b);
                    return $c + ($a === null ? 1 : 0);
                }
                """);
        Path script = dir.resolve("worker_req.php");
        Files.writeString(script, """
                <?php
                echo work(25);
                """);
        B1CodeCache cache = new B1CodeCache();
        ByteArrayOutputStream reqOut = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(reqOut);
        ctx.shareCode(cache);
        B1Object.release(ctx, B1Compiler.runScript(ctx, boot, 7500));
        B1Snapshot snap = ctx.freezePureData();

        Field frameDepthField = B1RequestContext.class.getDeclaredField("frameDepth");
        Field valueSpField = B1RequestContext.class.getDeclaredField("valueSp");
        frameDepthField.setAccessible(true);
        valueSpField.setAccessible(true);

        for (int req = 0; req < 15; req++) {
            reqOut.reset();
            ctx.restoreFrom(snap);
            Object res = B1Compiler.runScript(ctx, script, 7500);
            B1Object.release(ctx, res);
            assertEquals("327", reqOut.toString(StandardCharsets.UTF_8));
            assertEquals(0, ctx.liveDestructibleCount(), "request " + req);
            assertEquals(0, ctx.gcRootCount(), "request " + req);
            assertEquals(0, frameDepthField.getInt(ctx), "frameDepth balanced after req " + req);
            assertEquals(0, valueSpField.getInt(ctx), "valueSp balanced after req " + req);
        }
        ctx.shutdown();
    }

    // ---------------------------------------------------------------- 2. PcreCore Cache, Matcher & Small-Array Pooling

    @Test
    void pcreCacheEvictionNestedCallbackAndSubjectBoundaries(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("pcre_pass.php");
        Files.writeString(script, """
                <?php
                // > 20 distinct patterns exercising direct-mapped cache hits + eviction + HashMap fallback
                $hits = 0;
                for ($round = 0; $round < 3; $round++) {
                    for ($p = 0; $p < 24; $p++) {
                        $pat = "/tok{$p}_(\\d+)/u";
                        if (preg_match($pat, "prefix tok{$p}_42 suffix", $m) === 1 && $m[1] === '42') {
                            $hits++;
                        }
                    }
                }
                // Empty, 1-byte, ASCII /u, multi-byte UTF-8 /u, large (>8KB) subjects
                $mEmpty = ['stale'];
                $rEmpty = preg_match('/a/u', '', $mEmpty);
                $rOne = preg_match('/^(a)$/u', 'a', $mOne);
                $rUtf = preg_match('/(zażółć)/u', 'hello zażółć world', $mUtf);
                $large = str_repeat('abcdefgh', 1200) . 'NEEDLE_99' . str_repeat('xyz', 100);
                $rLarge = preg_match('/NEEDLE_(\\d+)/u', $large, $mLarge);

                // Nested preg_replace_callback (re-entrant Matcher acquisition + small groups array pooling)
                $nested = preg_replace_callback('/\\[([a-z0-9:]+)\\]/u', function ($outer) {
                    return preg_replace_callback('/([a-z]+):(\\d+)/u', function ($inner) {
                        return strtoupper($inner[1]) . '=' . ((int)$inner[2] * 2);
                    }, $outer[1]);
                }, 'A [foo:3] B [bar:7] C');

                // Invalid UTF-8 under /u sets PREG_BAD_UTF8_ERROR
                $badRes = @preg_match('/a/u', "\\xFF\\xFE");
                $badErr = preg_last_error();

                // Repeated template preg_replace
                $rep = '';
                for ($i = 0; $i < 5; $i++) {
                    $rep = preg_replace('/(\\w+)-(\\d+)/', '$2:$1', 'item-10 item-20');
                }
                echo "$hits|$rEmpty:", count($mEmpty), "|$rOne:", $mOne[1], "|$rUtf:", $mUtf[1],
                     "|$rLarge:", $mLarge[1], "|$nested|", ($badRes === false ? 'F' : 'T'), ":$badErr|$rep\\n";
                """);
        String expected = "72|0:0|1:a|1:zażółć|1:99|A FOO=6 B BAR=14 C|F:4|10:item 20:item\n";
        assertEquals(expected, runToEnd(script, new B1CodeCache()));
    }

    // ---------------------------------------------------------------- 3. SWAR Ascii + MbCore / B1MbBuiltins

    @Test
    void swarAsciiAndMbCoreBoundarySweep() {
        for (int len = 0; len <= 64; len++) {
            byte[] ascii = new byte[len];
            Arrays.fill(ascii, (byte) 'a');
            assertTrue(Ascii.isAscii(ascii), "len=" + len);
            assertEquals(-1, Ascii.firstNonAscii(ascii), "len=" + len);
            assertTrue(MbCore.checkBytes(ascii, MbCore.UTF_8));
            assertTrue(MbCore.checkBytes(ascii, MbCore.ASCII));
            assertEquals(len, MbCore.strlen(ascii, MbCore.UTF_8));
            assertSame(ascii, MbCore.scrub(new CoreState(v -> false), ascii, MbCore.UTF_8));

            for (int pos = 0; pos < len; pos++) {
                byte[] mixed = ascii.clone();
                mixed[pos] = (byte) 0xC3;
                assertFalse(Ascii.isAscii(mixed), "len=" + len + " pos=" + pos);
                assertEquals(pos, Ascii.firstNonAscii(mixed), "len=" + len + " pos=" + pos);
                assertFalse(MbCore.checkBytes(mixed, MbCore.ASCII));
            }
        }
        // substrRangePacked: 0, 1, full, negative start/length, UTF-8
        byte[] ascii = "YYYY-MM-DD HH:mm:ss".getBytes(StandardCharsets.US_ASCII);
        long r1 = MbCore.substrRangePacked(ascii, 4, 1L, MbCore.UTF_8);
        assertEquals(4, (int) (r1 >>> 32));
        assertEquals(5, (int) r1);
        long rFull = MbCore.substrRangePacked(ascii, 0, null, MbCore.UTF_8);
        assertEquals(0, (int) (rFull >>> 32));
        assertEquals(ascii.length, (int) rFull);
        long rNeg = MbCore.substrRangePacked(ascii, -2, null, MbCore.UTF_8);
        assertEquals(17, (int) (rNeg >>> 32));
        assertEquals(19, (int) rNeg);
        long rEmpty = MbCore.substrRangePacked(ascii, 50, 1L, MbCore.UTF_8);
        assertEquals(0L, rEmpty);

        byte[] utf8 = "aąbć".getBytes(StandardCharsets.UTF_8); // bytes: 'a'(1) 'ą'(2) 'b'(1) 'ć'(2) = 6 bytes, 4 chars
        assertEquals(4L, MbCore.strlen(utf8, MbCore.UTF_8));
        long rU = MbCore.substrRangePacked(utf8, 1, 2L, MbCore.UTF_8);
        assertEquals("ąb", new String(Arrays.copyOfRange(utf8, (int) (rU >>> 32), (int) rU), StandardCharsets.UTF_8));
    }

    @Test
    void mbStringBuiltinsAsciiAndUtf8Parity(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("mb_pass.php");
        Files.writeString(script, """
                <?php
                $fmt = 'YYYY-MM-DD HH:mm:ss';
                $tokens = '';
                $n = mb_strlen($fmt, 'UTF-8');
                for ($i = 0; $i < $n; $i++) {
                    $tokens .= mb_substr($fmt, $i, 1, 'UTF-8');
                }
                $utf = 'Zażółć Gęślą Jaźń';
                $sub = mb_substr($utf, 1, 5, 'UTF-8');
                $neg = mb_substr($utf, -4, 4, 'UTF-8');
                $lowAscii = mb_strtolower('HELLO_WORLD_123', 'UTF-8');
                $upAscii = mb_strtoupper('hello_world_123', 'UTF-8');
                $lowUtf = mb_strtolower('ÄÖÜ_ABC', 'UTF-8');
                $upUtf = mb_strtoupper('äöü_abc', 'UTF-8');
                $scrubOk = mb_scrub('pure_ascii_1234567890', 'UTF-8');
                $chkAscii = mb_check_encoding('hello world 1234567890', 'ASCII') ? '1' : '0';
                $chkUtf = mb_check_encoding($utf, 'UTF-8') ? '1' : '0';
                $chkBad = mb_check_encoding("abc\\xFFdef", 'UTF-8') ? '1' : '0';
                $ordA = mb_ord('A', 'UTF-8');
                $ordPl = mb_ord('ą', 'UTF-8');
                echo "$n|", ($tokens === $fmt ? 'EQ' : 'NE'), "|$sub|$neg|$lowAscii|$upAscii|$lowUtf|$upUtf|$scrubOk|$chkAscii$chkUtf$chkBad|$ordA|$ordPl\\n";
                """);
        assertEquals("19|EQ|ażółć|Jaźń|hello_world_123|HELLO_WORLD_123|äöü_abc|ÄÖÜ_ABC|pure_ascii_1234567890|110|65|261\n",
                runToEnd(script, new B1CodeCache()));
    }

    // ---------------------------------------------------------------- 4. Precomputed Flags & Flat Lookups

    @Test
    void precomputedClassFlagsFlatLookupsAndCoreConstants(@TempDir Path dir) throws Exception {
        // CoreConstants flat table parity across BASE, CurlConstants, SOCKET, XmlOptions/DOM, B1_EXTENSIONS
        assertEquals(8L, CoreConstants.value("PHP_INT_SIZE"));
        assertEquals(8L, CoreConstants.b1Value("PHP_INT_SIZE"));
        assertEquals(10002L, CoreConstants.value("CURLOPT_URL"));
        assertEquals(10002L, CoreConstants.b1Value("CURLOPT_URL"));
        assertEquals(4L, CoreConstants.value("STREAM_CLIENT_CONNECT"));
        assertEquals(1L, CoreConstants.value("XML_ELEMENT_NODE"));
        assertEquals(20914L, CoreConstants.value("LIBXML_VERSION"));
        assertEquals("20914", CoreConstants.value("LIBXML_LOADED_VERSION"));
        assertNull(CoreConstants.value("OPENSSL_RAW_DATA"));
        assertEquals(1L, CoreConstants.b1Value("OPENSSL_RAW_DATA"));
        assertEquals(31L, CoreConstants.b1Value("FORCE_GZIP"));
        assertEquals(2L, CoreConstants.b1Value("PHP_SESSION_ACTIVE"));
        assertNull(CoreConstants.b1Value("DEFINITELY_NOT_A_CONSTANT"));

        Path script = dir.resolve("flags_and_lookups.php");
        Files.writeString(script, """
                <?php
                $dtors = [];
                class MySpl extends ArrayObject {
                    public function __destruct() { global $dtors; $dtors[] = 'spl'; }
                }
                class MyDate extends DateTimeImmutable {
                    public const CUSTOM = 'ok';
                    public function __destruct() { global $dtors; $dtors[] = 'date'; }
                }
                class BaseP {
                    private string $secret = 'base';
                    public function readBase(): string { return $this->secret; }
                }
                class SubP extends BaseP {
                    private string $secret = 'sub';
                    public function readSub(): string { return $this->secret; }
                }
                $spl = new MySpl(['a' => 1]);
                $dt = new MyDate('2026-05-06 07:08:09', new DateTimeZone('UTC'));
                $sub = new SubP();
                $depr = '';
                set_error_handler(function ($no, $msg) use (&$depr) { $depr = $msg; return true; });
                $rfc = MyDate::RFC7231;
                restore_error_handler();
                $out = [
                    $spl instanceof ArrayObject ? '1' : '0',
                    $spl instanceof Countable ? '1' : '0',
                    $spl['a'],
                    $dt instanceof DateTimeImmutable ? '1' : '0',
                    $dt instanceof DateTimeInterface ? '1' : '0',
                    $dt->format('Y-m-d'),
                    MyDate::CUSTOM,
                    str_contains($depr, 'RFC7231') ? 'DEPR' : 'NONE',
                    $rfc,
                    $sub->readBase() . ':' . $sub->readSub(),
                    method_exists($sub, 'readSub') ? '1' : '0',
                    method_exists('SubP', 'nope') ? '1' : '0',
                    is_subclass_of($dt, 'DateTimeImmutable') ? '1' : '0',
                    is_a($dt, 'DateTimeInterface') ? '1' : '0',
                ];
                unset($spl, $dt);
                echo implode('|', $out), '|', implode(',', $dtors), "\\n";
                """);
        assertEquals("1|1|1|1|1|2026-05-06|ok|DEPR|D, d M Y H:i:s \\G\\M\\T|base:sub|1|0|1|1|spl,date\n",
                runToEnd(script, new B1CodeCache()));
    }

    // ---------------------------------------------------------------- 5. DateTimeCore / DateParser / DateFormat

    @Test
    void dateTimeLazyClockZoneCacheAndByteFormat(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("datetime_pass.php");
        Files.writeString(script, """
                <?php
                date_default_timezone_set('UTC');
                // Full createFromFormat (skips clock read) + cached zone hits + switching zones
                $d1 = DateTimeImmutable::createFromFormat('Y-m-d H:i:s', '2026-07-04 15:30:45', new DateTimeZone('UTC'));
                $err1 = DateTimeImmutable::getLastErrors();
                $f1 = $d1->format('Y-m-d H:i:s|D l F M S w N z W o t L y x X a A g G h u v|I p P O T e Z|c|r|U|\\Y');

                // Switch timezone to America/New_York (DST active in July) and +05:30 offset
                $dNy = DateTimeImmutable::createFromFormat('Y-m-d H:i:s', '2026-07-04 15:30:45', new DateTimeZone('America/New_York'));
                $fNy = $dNy->format('Y-m-d H:i:s I P O T e Z');
                $dOff = new DateTimeImmutable('2026-07-04 15:30:45', new DateTimeZone('+05:30'));
                $fOff = $dOff->format('Y-m-d H:i:s I P O T e Z');

                // Date-only string zeroes time (skips clock), partial format fills current time (lazy clock)
                $dDateOnly = new DateTimeImmutable('2026-03-15');
                $dPartial = DateTimeImmutable::createFromFormat('Y-m-d', '2026-03-15');
                $dBang = DateTimeImmutable::createFromFormat('!Y-m-d', '2026-03-15');
                $dNow = new DateTimeImmutable('now');

                // Invalid parse populates lastErrors cleanly (lazy NO_ERRORS -> mutable Errors)
                $bad = DateTimeImmutable::createFromFormat('Y-m-d', 'not-a-date');
                $errBad = DateTimeImmutable::getLastErrors();
                // Subsequent clean parse resets lastErrors back to false
                $dOk = new DateTimeImmutable('2026-01-02 03:04:05');
                $errOk = DateTimeImmutable::getLastErrors();

                // date() / gmdate() / idate()
                $ts = $d1->getTimestamp();
                $proc = gmdate('Y-m-d H:i:s', $ts) . '|' . idate('Y', $ts) . '|' . idate('W', $ts) . '|' . idate('Z', $ts);

                echo ($err1 === false ? 'NOERR' : 'ERR'), "\\n";
                echo $f1, "\\n";
                echo $fNy, "\\n";
                echo $fOff, "\\n";
                echo $dDateOnly->format('Y-m-d H:i:s'), '|', $dBang->format('Y-m-d H:i:s'), '|',
                     ($dPartial->format('Y-m-d') === '2026-03-15' ? 'P_OK' : 'P_BAD'), '|',
                     ($dNow->getTimestamp() > 1700000000 ? 'NOW_OK' : 'NOW_BAD'), "\\n";
                echo ($bad === false ? 'BAD_F' : 'BAD_T'), '|', $errBad['error_count'], '|', ($errOk === false ? 'OK_F' : 'OK_T'), "\\n";
                echo $proc, "\\n";
                """);
        String out = runToEnd(script, new B1CodeCache());
        String[] lines = out.split("\n");
        assertEquals(7, lines.length, out);
        assertEquals("NOERR", lines[0]);
        assertEquals("2026-07-04 15:30:45|Sat Saturday July Jul th 6 6 184 27 2026 31 0 26 2026 +2026 pm PM 3 15 03 000000 000|0 Z +00:00 +0000 UTC UTC 0|2026-07-04T15:30:45+00:00|Sat, 04 Jul 2026 15:30:45 +0000|1783179045|Y", lines[1]);
        assertEquals("2026-07-04 15:30:45 1 -04:00 -0400 EDT America/New_York -14400", lines[2]);
        assertEquals("2026-07-04 15:30:45 0 +05:30 +0530 GMT+0530 +05:30 19800", lines[3]);
        assertEquals("2026-03-15 00:00:00|2026-03-15 00:00:00|P_OK|NOW_OK", lines[4]);
        assertTrue(lines[5].startsWith("BAD_F|") && lines[5].endsWith("|OK_F"), lines[5]);
        assertEquals("2026-07-04 15:30:45|2026|27|0", lines[6]);
    }

    // ---------------------------------------------------------------- 6. Backtrace, Trait Builtins & Array Union

    @Test
    void debugBacktraceOptionsLimitTraitsAndArrayUnionCow(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("trace_and_traits.php");
        Files.writeString(script, """
                <?php
                trait TLeaf {}
                trait TMid { use TLeaf; }
                trait TTop { use TMid; }
                interface IA {}
                interface IB extends IA {}
                class ParentC implements IB { use TTop; }
                class ChildC extends ParentC {
                    public function traceMe(#[\\SensitiveParameter] string $secret, int $n) {
                        $tAll = debug_backtrace(DEBUG_BACKTRACE_PROVIDE_OBJECT, 0);
                        $tLim1 = debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS, 1);
                        $tLim2 = debug_backtrace(DEBUG_BACKTRACE_PROVIDE_OBJECT | DEBUG_BACKTRACE_IGNORE_ARGS, 2);
                        return [
                            count($tAll),
                            $tAll[0]['class'],
                            $tAll[0]['type'],
                            $tAll[0]['function'],
                            $tAll[0]['object'] === $this ? 'OBJ' : 'NO',
                            $tAll[0]['args'][0] instanceof SensitiveParameterValue ? 'SENS' : 'PLAIN',
                            $tAll[0]['args'][1],
                            count($tLim1),
                            array_key_exists('args', $tLim1[0]) ? 'ARGS' : 'NOARGS',
                            array_key_exists('object', $tLim1[0]) ? 'OBJ' : 'NOOBJ',
                            count($tLim2),
                            $tLim2[1]['function'],
                        ];
                    }
                    public static function callStatic(ChildC $c) {
                        return $c->traceMe('pw', 7);
                    }
                }
                function trait_uses_recursive($class) {
                    if (is_object($class)) {
                        $class = get_class($class);
                    }
                    $results = [];
                    foreach (array_reverse(class_parents($class) ?: []) + [$class => $class] as $c) {
                        $traits = class_uses($c) ?: [];
                        foreach ($traits as $t) {
                            $traits += trait_uses_recursive_inner($t);
                        }
                        $results += $traits;
                    }
                    return array_unique($results);
                }
                function trait_uses_recursive_inner($trait) {
                    $traits = class_uses($trait) ?: [];
                    foreach ($traits as $t) {
                        $traits += trait_uses_recursive_inner($t);
                    }
                    return $traits;
                }
                $c = new ChildC();
                $r1 = ChildC::callStatic($c);
                $r2 = ChildC::callStatic($c); // warm TraceMeta cache

                // COW safety on cached frozen class_uses / class_parents / class_implements
                $u1 = class_uses(ParentC::class);
                $u1['Fake'] = 'Fake';
                $u2 = class_uses(ParentC::class);
                $p1 = class_parents(ChildC::class);
                $p1['Fake'] = 'Fake';
                $p2 = class_parents(ChildC::class);
                $i1 = class_implements(ChildC::class);
                $i1['Fake'] = 'Fake';
                $i2 = class_implements(ChildC::class);

                // Array union COW + hole preservation on [] + $holed
                $a = ['x' => 1, 'y' => 2];
                $uEmpty = $a + [];
                $uEmpty['z'] = 3;
                $holed = [0 => 'a', 1 => 'b'];
                unset($holed[1]);
                $uHoled = [] + $holed;
                $uHoled[] = 'c'; // PHP next key on [] + $holed is 1 (not 2!)

                echo implode('|', $r1), "\\n";
                echo ($r1 === $r2 ? 'SAME' : 'DIFF'), "\\n";
                echo implode(',', trait_uses_recursive($c)), "\\n";
                echo count($u2), '|', count($p2), '|', count($i2), "\\n";
                echo count($a), '|', count($uEmpty), '|', implode(',', array_keys($uHoled)), "\\n";
                """);
        String expected = """
                2|ChildC|->|traceMe|OBJ|SENS|7|1|NOARGS|NOOBJ|2|callStatic
                SAME
                TTop,TMid,TLeaf
                1|1|2
                2|3|0,1
                """;
        assertEquals(expected, runToEnd(script, new B1CodeCache()));
    }

    // ---------------------------------------------------------------- 7. Concurrent Workers Sharing B1CodeCache

    @Test
    void concurrentWorkersShareCodeCacheAcrossAllTargets(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("concurrent_w5_7b.php");
        Files.writeString(script, """
                <?php
                trait SharedT {}
                class SharedC {
                    use SharedT;
                    public function run(int $n): string {
                        $x = null;
                        $c = func_num_args();
                        $dt = DateTimeImmutable::createFromFormat('Y-m-d H:i:s', '2026-08-09 10:11:12', new DateTimeZone('UTC'));
                        $fmt = $dt->format('Y-m-d H:i:s');
                        $sub = mb_substr($fmt, 0, 10, 'UTF-8');
                        $rep = preg_replace_callback('/(\\d+)/u', fn($m) => (string)((int)$m[1] + $n), $sub);
                        $tr = debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS, 1);
                        $uses = class_uses($this);
                        return "$c|$rep|{$tr[0]['class']}::{$tr[0]['function']}|" . count($uses);
                    }
                }
                echo (new SharedC())->run(1);
                """);
        B1CodeCache cache = new B1CodeCache();
        int threads = 4;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    String last = null;
                    for (int i = 0; i < 10; i++) {
                        last = runToEnd(script, cache);
                    }
                    return last;
                }));
            }
            for (Future<String> f : futures) {
                assertEquals("1|2027-9-10|SharedC::run|1", f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- 8. R1 Adversarial Review Regressions

    @Test
    void foreachCursorStartSurvivesValueStackReallocation(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_foreach_grow.php");
        Files.writeString(script, """
                <?php
                function grow(int $n) {
                    $a = $n; $b = $n; $c = $n; $d = $n;
                    $k = func_num_args(); // forces pooled frame-mode
                    return $n > 1 ? grow($n - 1) : $k;
                }
                function gen(): Generator {
                    grow(50); // reallocates ctx.valueStack (256 -> 512+)
                    yield 1;
                    yield 2;
                }
                class GrowAgg implements IteratorAggregate {
                    public function getIterator(): Traversable {
                        grow(50);
                        return new ArrayIterator([10, 20]);
                    }
                }
                function run_foreach() {
                    $x = func_num_args(); // forces pooled frame-mode
                    $out = [];
                    foreach (gen() as $v) $out[] = $v;
                    $out2 = [];
                    foreach (new GrowAgg() as $v) $out2[] = $v;
                    return implode(',', $out) . '|' . implode(',', $out2);
                }
                echo run_foreach(), "\\n";
                """);
        assertEquals("1,2|10,20\n", runToEnd(script, new B1CodeCache()));
    }

    @Test
    void dateTimeCreateFromFormatZoneBeforeBangDoesNotNpe(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_date_ebang.php");
        Files.writeString(script, """
                <?php
                date_default_timezone_set('Europe/Warsaw');
                $cases = [
                    ['e !Y-m-d H:i:s', 'Europe/Paris 2026-01-01 12:00:00'],
                    ['Y-m-d H:i:s e!', '2026-01-01 12:00:00 America/New_York'],
                    ['e!', 'Asia/Tokyo'],
                    ['e !d', 'Asia/Tokyo 15'],
                    ['T!', 'UTC'],
                ];
                foreach ($cases as [$fmt, $in]) {
                    $d = DateTime::createFromFormat($fmt, $in);
                    echo $d->format('Y-m-d H:i:s.u e T P U I'), "\\n";
                }
                """);
        String expected = """
                2026-01-01 12:00:00.000000 Europe/Warsaw CET +01:00 1767265200 0
                1970-01-01 00:00:00.000000 Europe/Warsaw CET +01:00 -3600 0
                1970-01-01 00:00:00.000000 Europe/Warsaw CET +01:00 -3600 0
                1970-01-15 00:00:00.000000 Europe/Warsaw CET +01:00 1206000 0
                1970-01-01 00:00:00.000000 Europe/Warsaw CET +01:00 -3600 0
                """;
        assertEquals(expected, runToEnd(script, new B1CodeCache()));
    }

    @Test
    void arrayUnionEmptiedWithFrozenPreservesNextKey(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_array_union_next.php");
        Files.writeString(script, """
                <?php
                $c = [5 => 'a'];
                unset($c[5]);
                $d = $c + ['x' => 'b'];
                $d[] = 'z';
                $neg = [-5 => 'a'];
                unset($neg[-5]);
                $e = $neg + ['x' => 'b'];
                $e[] = 'z';
                echo implode(',', array_keys($d)), '|', implode(',', array_keys($e)), "\\n";
                """);
        assertEquals("x,6|x,-4\n", runToEnd(script, new B1CodeCache()));
    }

    @Test
    void pregMatchNoMatchOverwritesMatchesMutatedByDestructor(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_preg_match_dtor.php");
        Files.writeString(script, """
                <?php
                class MutateMatchesDtor {
                    public function __destruct() {
                        $GLOBALS['m'] = 'from dtor';
                    }
                }
                $m = new MutateMatchesDtor();
                $r1 = preg_match('/x/', 'a', $m);
                $ok1 = is_array($m) && count($m) === 0 ? 'EMPTY' : var_export($m, true);

                $m = new MutateMatchesDtor();
                $r2 = preg_match('/x/', 'a', $m, 0, 5);
                $ok2 = is_array($m) && count($m) === 0 ? 'EMPTY' : var_export($m, true);

                echo ($r1 === 0 ? '0' : 'BAD'), '|', $ok1, '|', ($r2 === false ? 'F' : 'BAD'), '|', $ok2, "\\n";
                """);
        assertEquals("0|EMPTY|F|EMPTY\n", runToEnd(script, new B1CodeCache()));
    }

    @Test
    void pregGrepFastPathHandlesThrowingInputDestructorWithoutLeaks(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_preg_grep_dtor.php");
        Files.writeString(script, """
                <?php
                $dtors = [];
                class ClearAndMatch {
                    public string $label;
                    public bool $fail;
                    public function __construct(string $label, bool $fail = false) {
                        $this->label = $label;
                        $this->fail = $fail;
                    }
                    public function __toString(): string {
                        $GLOBALS['in'] = null;
                        if ($this->fail) throw new RuntimeException('str_boom');
                        return 'match';
                    }
                    public function __destruct() {
                        global $dtors;
                        $dtors[] = $this->label;
                    }
                }
                class ThrowingDtor {
                    public function __toString(): string { return 'nope'; }
                    public function __destruct() { throw new RuntimeException('dtor_boom'); }
                }

                // 2-arg run2 fast path: grep succeeds, input.release throws -> owned result released (no leak)
                $in = [new ClearAndMatch('r2'), new ThrowingDtor()];
                try {
                    preg_grep('/match/', $in);
                    $c1 = 'NO_THROW';
                } catch (RuntimeException $e) {
                    $c1 = $e->getMessage() . ':' . ($e->getPrevious() ? $e->getPrevious()->getMessage() : 'none');
                }

                // 3-arg run3 fast path: grep throws AND input.release throws -> chained, original preserved
                $in = [new ClearAndMatch('r3', true), new ThrowingDtor()];
                try {
                    preg_grep('/match/', $in, 0);
                    $c2 = 'NO_THROW';
                } catch (RuntimeException $e) {
                    $c2 = $e->getMessage() . ':' . ($e->getPrevious() ? $e->getPrevious()->getMessage() : 'none');
                }

                echo "$c1|$c2|", implode(',', $dtors), "\\n";
                """);
        assertEquals("dtor_boom:none|dtor_boom:str_boom|r2,r3\n", runToEnd(script, new B1CodeCache()));
    }

    @Test
    void mbCheckEncodingNamedEncodingArgumentTreatsOmittedValueAsNull(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_mb_check_named.php");
        Files.writeString(script, """
                <?php
                try {
                    mb_check_encoding(encoding: 'UTF-8');
                    echo 'UNEXPECTED_OK';
                } catch (Throwable $e) {
                    echo 'PHP_THROW:' . get_class($e) . ':' . $e->getMessage();
                }
                """);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(out);
        UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
                () -> B1Compiler.runScript(ctx, script, 7500));
        assertTrue(ex.getMessage().contains("mb_check_encoding() of the request's input"), ex.getMessage());
        assertEquals("", out.toString(StandardCharsets.UTF_8));
    }

    @Test
    void builtinArgumentConversionOrderAndPregQuoteNullableTypeError(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("r1_arg_order.php");
        Files.writeString(script, """
                <?php
                function catchMsg(callable $fn): string {
                    try {
                        $fn();
                        return 'OK';
                    } catch (TypeError $e) {
                        return $e->getMessage();
                    }
                }
                $o = new stdClass();
                echo catchMsg(fn() => class_exists([], [])), "\\n";
                echo catchMsg(fn() => interface_exists([], [])), "\\n";
                echo catchMsg(fn() => trait_exists([], [])), "\\n";
                echo catchMsg(fn() => enum_exists([], [])), "\\n";
                echo catchMsg(fn() => is_a($o, [], [])), "\\n";
                echo catchMsg(fn() => is_subclass_of($o, [], [])), "\\n";
                echo catchMsg(fn() => mb_substr([], 0, 'x')), "\\n";
                echo catchMsg(fn() => mb_substr([], 0, 1, [])), "\\n";
                echo catchMsg(fn() => mb_substr('abc', [], 'x')), "\\n";
                echo catchMsg(fn() => preg_quote('a', [])), "\\n";

                $deprs = [];
                set_error_handler(function ($no, $msg) use (&$deprs) { $deprs[] = $msg; return true; });
                class_exists(null, null);
                mb_substr(null, 0, 2.5);
                restore_error_handler();
                echo count($deprs), '|',
                     str_contains($deprs[0], 'parameter #1 ($class)') ? 'C1' : 'BAD', '|',
                     str_contains($deprs[1], 'parameter #2 ($autoload)') ? 'C2' : 'BAD', '|',
                     str_contains($deprs[2], 'parameter #1 ($string)') ? 'M1' : 'BAD', '|',
                     str_contains($deprs[3], 'float') ? 'M3' : 'BAD', "\\n";
                """);
        String expected = """
                class_exists(): Argument #1 ($class) must be of type string, array given
                interface_exists(): Argument #1 ($interface) must be of type string, array given
                trait_exists(): Argument #1 ($trait) must be of type string, array given
                enum_exists(): Argument #1 ($enum) must be of type string, array given
                is_a(): Argument #2 ($class) must be of type string, array given
                is_subclass_of(): Argument #2 ($class) must be of type string, array given
                mb_substr(): Argument #1 ($string) must be of type string, array given
                mb_substr(): Argument #1 ($string) must be of type string, array given
                mb_substr(): Argument #2 ($start) must be of type int, array given
                preg_quote(): Argument #2 ($delimiter) must be of type ?string, array given
                4|C1|C2|M1|M3
                """;
        assertEquals(expected, runToEnd(script, new B1CodeCache()));
    }

    @Test
    void pcreSubjectCacheHasNoStaticNativeMemorySegment() {
        boolean foundSubjectCache = false;
        for (Class<?> nested : PcreCore.class.getDeclaredClasses()) {
            if ("SubjectCache".equals(nested.getSimpleName())) {
                foundSubjectCache = true;
                for (Field f : nested.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        assertNotEquals(MemorySegment.class, f.getType(),
                                "Build-time initialized SubjectCache must not hold static MemorySegment: " + f.getName());
                    }
                }
            }
        }
        assertTrue(foundSubjectCache);
    }
}
