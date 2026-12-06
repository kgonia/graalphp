<?php
// PHP 8.5.13 oracle regression tests for Laravel 13 end-to-end boot fixes:
// WeakMap/WeakReference, mb_convert_encoding/iconv, stream_isatty, array_walk COW/replace,
// expression-context array destructuring, is_callable($syntax_only, $callable_name),
// header() status code tracking, headers_sent($file, $line).

class WVal {
    public function __construct(public string $tag) {}
    public function __destruct() { echo "dtor:", $this->tag, "\n"; }
}
class WKey {
    public function __construct(public string $name) {}
}
class BootApp {
    public array $providers = ['A', 'B'];
    public array $booted = [];
    public function boot(): void {
        array_walk($this->providers, function ($p) {
            $this->booted[] = $p;
            if ($p === 'A') $this->providers[] = 'C';
        });
    }
}
class InvObj { public function __invoke() {} }
class PlainObj {}

function test_headers_before(): void {
    $hsFile0 = 'x';
    $hsLine0 = -1;
    $hs0 = headers_sent($hsFile0, $hsLine0);
    header('HTTP/1.1 201 Created');
    $code1 = http_response_code();
    header('X-Custom: ok', true, 202);
    $code2 = http_response_code();
    echo "hs0:", var_export($hs0, true), ":", is_string($hsFile0) ? 'S' : 'N', ":", is_int($hsLine0) ? 'I' : 'N', "\n";
    echo "h1:", var_export($code1, true), " h2:", var_export($code2, true), "\n";
}

function test_weak(): void {
    $wm = new WeakMap();
    $k1 = new WKey('k1');
    $k2 = new WKey('k2');
    $wm[$k1] = null;
    var_dump(isset($wm[$k1]), $wm->offsetExists($k1), $wm[$k1], count($wm));

    $wm[$k2] = new WVal('v2');
    echo "before unset k2 count=", count($wm), "\n";
    unset($k2);
    echo "after unset k2 count=", count($wm), "\n";

    $k3 = new WKey('k3');
    $wm[$k3] = ['a' => 1];
    $wm[$k3]['b'] = 2;
    echo "dim:", $wm[$k3]['a'], ",", $wm[$k3]['b'], "\n";

    $cl = fn() => 42;
    $wm[$cl] = 'closure-val';
    echo "closure:", $wm[$cl], "\n";

    $clone = clone $wm;
    $clone[$k1] = 'cloned-k1';
    echo "orig-k1=", var_export($wm[$k1], true), " clone-k1=", $clone[$k1], "\n";
    $iterOut = [];
    foreach ($wm as $k => $v) {
        $iterOut[] = ($k instanceof WKey ? $k->name : 'Closure') . '=' . (is_array($v) ? count($v) : var_export($v, true));
    }
    echo "iter:", implode(';', $iterOut), "\n";
    unset($wm[$k3]);
    echo "after unset offset count=", count($wm), " clone=", count($clone), "\n";

    $kMissing = new WKey('missing');
    try { $wm[$kMissing]; } catch (Throwable $e) { echo get_class($e), ":", str_contains($e->getMessage(), 'not contained in WeakMap') ? 'OK' : $e->getMessage(), "\n"; }
    try { $wm['bad']; } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }
    try { $wm[] = 1; } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }
    try { $wm->dyn = 1; } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }
    try { serialize($wm); } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }

    try { new WeakReference(); } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }
    $wr1 = WeakReference::create($k1);
    $wr2 = WeakReference::create($k1);
    echo "wr_same=", ($wr1 === $wr2 ? '1' : '0'), " wr_get=", ($wr1->get() === $k1 ? '1' : '0'), "\n";
    try { clone $wr1; } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }
    try { serialize($wr1); } catch (Throwable $e) { echo get_class($e), ":", $e->getMessage(), "\n"; }
    unset($k1);
    echo "wr_dead=", var_export($wr1->get(), true), " wm_count=", count($wm), " clone_count=", count($clone), "\n";
}

function test_mb_iconv(): void {
    echo "mb1:", mb_convert_encoding("Hello", "UTF-8"), "\n";
    echo "mb2:", bin2hex(mb_convert_encoding("\xE9", "UTF-8", "ISO-8859-1")), "\n";
    echo "mb3:", bin2hex(mb_convert_encoding("\xC3\xA9", "ISO-8859-1", "UTF-8")), "\n";
    $mbArr = mb_convert_encoding(["a" => "\xE9", "n" => 5], "UTF-8", "ISO-8859-1");
    echo "mb4:", bin2hex($mbArr['a']), ",", $mbArr['n'], "\n";
    echo "mb5:", bin2hex(mb_convert_encoding("\xC3\xA9", "UTF-8", ["ASCII", "UTF-8", "ISO-8859-1"])), "\n";
    try { mb_convert_encoding("a", "NO_SUCH_ENC"); } catch (ValueError $e) { echo "mb_err:", get_class($e), "\n"; }

    echo "ic1:", bin2hex(iconv("ISO-8859-1", "UTF-8", "\xE9")), "\n";
    echo "ic2:", bin2hex(iconv("UTF-8", "ISO-8859-1", "\xC3\xA9")), "\n";
    echo "ic3:", iconv("UTF-8", "UTF-8//IGNORE", "a\xFFb"), "\n";
    $icBad = @iconv("UTF-8", "UTF-8", "a\xFFb");
    echo "ic4:", var_export($icBad, true), "\n";
}

function test_tty(): void {
    $mem = fopen("php://memory", "r+");
    echo "tty_mem=", var_export(stream_isatty($mem), true), "\n";
    fclose($mem);
    echo "tty_stdout=", var_export(stream_isatty(STDOUT), true), "\n";
    try { stream_isatty("not-a-stream"); } catch (TypeError $e) { echo "tty_err:", get_class($e), "\n"; }
}

function test_array_walk(): void {
    $aw1 = [1, 2, 3];
    $seen1 = [];
    array_walk($aw1, function ($v, $k) use (&$aw1, &$seen1) {
        $seen1[] = "$k:$v";
        if ($v === 1) $aw1[] = 4;
    });
    echo "aw1:", implode(',', $seen1), "|", implode(',', $aw1), "\n";

    $aw2 = [10, 20];
    $seen2 = [];
    array_walk($aw2, function (&$v, $k) use (&$aw2, &$seen2) {
        $seen2[] = "$k:$v";
        $v *= 2;
        if ($k === 0) $aw2[] = 30;
    });
    echo "aw2:", implode(',', $seen2), "|", implode(',', $aw2), "\n";

    $aw3 = ['x', 'y'];
    $seen3 = [];
    $once = false;
    array_walk($aw3, function ($v, $k) use (&$aw3, &$seen3, &$once) {
        $seen3[] = "$k:$v";
        if (!$once) { $once = true; $aw3 = ['z', 'w']; }
    });
    echo "aw3:", implode(',', $seen3), "|", implode(',', $aw3), "\n";

    $bapp = new BootApp();
    $bapp->boot();
    echo "aw4:", implode(',', $bapp->booted), "|", implode(',', $bapp->providers), "\n";
}

function test_destructure(): void {
    $res1 = [$da, $db] = [10, 20];
    echo "de1:", $da, ",", $db, ",", implode(':', $res1), "\n";

    $res2 = [[$dx, $dy], $dz] = [[1, 2], 3];
    echo "de2:", $dx, ",", $dy, ",", $dz, ",", count($res2), "\n";

    if (['k' => $dk, 'v' => $dv] = ['k' => 'foo', 'v' => 'bar']) {
        echo "de3:", $dk, "=", $dv, "\n";
    }

    $selfArr = ['first', 'second'];
    $res4 = [$selfArr, $d2] = $selfArr;
    echo "de4:", $selfArr, ",", $d2, ",", implode(':', $res4), "\n";

    $do = new stdClass();
    $darr = [];
    $res5 = [$do->p, $darr['x']] = ['P', 'X'];
    echo "de5:", $do->p, ",", $darr['x'], ",", implode(':', $res5), "\n";
}

function test_is_callable_and_headers_after(): void {
    $icCases = [
        '', 'foo', 'A::b', 123, null, true,
        new InvObj(), new PlainObj(),
        [], ['A', 'b'], [new PlainObj(), 'b'], ['A', 'b', 'c'],
        [1 => 'b', 0 => 'A'], ['a' => 'A', 'b' => 'b'], ['A', 123],
    ];
    foreach ($icCases as $idx => $val) {
        $cname = 'INIT';
        $ok = is_callable($val, true, $cname);
        echo "isc$idx:", ($ok ? 'T' : 'F'), ":", $cname, "\n";
    }
    $cname2 = '';
    $ok2 = is_callable('strlen', false, $cname2);
    echo "isc_real:", ($ok2 ? 'T' : 'F'), ":", $cname2, "\n";

    $hsFile = 'x';
    $hsLine = -1;
    $hs = headers_sent($hsFile, $hsLine);
    echo "hs:", var_export($hs, true), ":", is_string($hsFile) ? 'S' : 'N', ":", is_int($hsLine) ? 'I' : 'N', "\n";
}

test_headers_before();
test_weak();
test_mb_iconv();
test_tty();
test_array_walk();
test_destructure();
test_is_callable_and_headers_after();
