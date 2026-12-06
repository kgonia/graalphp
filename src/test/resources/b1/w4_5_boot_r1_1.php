<?php
// W4-5 Laravel boot review R1 (P0-1..P0-5, P1-1..P1-8) reproducers at top level, variables prefixed per part: p1_header, p0_walk
// ---- p1_header
set_error_handler(function($q0_n, $q0_s) { echo "ERR($q0_n): ", preg_replace('/output started at .*$/', 'output started at FILE', $q0_s), "\n"; return true; });
header('HTTP/1.1 200 OK');
header('Location: /redirect');
$q0_cLoc = http_response_code();
header('X-Neg: x', true, -5);
$q0_cNeg = http_response_code();
header('HTTP/1.1 301 Moved');
header('Location: /keep');
$q0_c301 = http_response_code();
header('HTTP/1.1 201 Created');
header('Location: /keep201');
$q0_c201 = http_response_code();
header('HTTP/1.1 200 OK');
header('Location: /x', true, 307);
$q0_c307 = http_response_code();
header('HTTP/1.1 200 OK');
header('location:/lower');
$q0_cLower = http_response_code();
header('HTTP/1.1 200 OK');
header('Location:');
$q0_cEmpty = http_response_code();
echo "loc=$q0_cLoc neg=$q0_cNeg c301=$q0_c301 c201=$q0_c201 c307=$q0_c307 lower=$q0_cLower empty=$q0_cEmpty\n";
header('HTTP/1.1 500 Late');
header('X-Late: 1', true, 503);
$q0_cLate = http_response_code();
$q0_f = 'x'; $q0_l = -1;
$q0_sent = headers_sent($q0_f, $q0_l);
echo "late=$q0_cLate sent=", var_export($q0_sent, true), " f_set=", var_export($q0_f !== '', true), " l_gt0=", var_export($q0_l > 0, true), " f_base=", basename($q0_f), " l=", $q0_l, "\n";
var_dump(http_response_code(404));
var_dump(http_response_code());
restore_error_handler();
// ---- p0_walk
$q1_a = [1, 2, 3];
$q1_b = null;
$q1_seen = [];
$q1_guard = 0;
array_walk($q1_a, function($q1_v, $q1_k) use (&$q1_a, &$q1_b, &$q1_seen, &$q1_guard) {
    $q1_seen[] = "$q1_k:$q1_v";
    if (++$q1_guard > 10) throw new RuntimeException("INFINITE_LOOP");
    if ($q1_v === 1) { $q1_b = $q1_a; $q1_a[] = 4; }
});
echo implode(',', $q1_seen), "|", implode(',', $q1_a), "|", implode(',', $q1_b), "\n";
$q1_a3 = ['a' => 1, 'b' => 2, 'c' => 3]; $q1_s3 = [];
array_walk($q1_a3, function($q1_v, $q1_k) use (&$q1_a3, &$q1_s3) { $q1_s3[] = "$q1_k:$q1_v"; if ($q1_k === 'a') unset($q1_a3['a']); });
echo "unset_curr=", implode(',', $q1_s3), "\n";
$q1_a5 = ['a' => 1, 'b' => 2, 'c' => 3]; $q1_s5 = [];
array_walk($q1_a5, function($q1_v, $q1_k) use (&$q1_a5, &$q1_s5) { $q1_s5[] = "$q1_k:$q1_v"; if ($q1_k === 'b') unset($q1_a5['a']); });
echo "unset_past=", implode(',', $q1_s5), "\n";
$q1_a6 = ['a' => 1, 'b' => 2, 'c' => 3, 'd' => 4]; $q1_s6 = [];
array_walk($q1_a6, function($q1_v, $q1_k) use (&$q1_a6, &$q1_s6) { $q1_s6[] = "$q1_k:$q1_v"; if ($q1_k === 'a') unset($q1_a6['b']); });
echo "unset_next=", implode(',', $q1_s6), "\n";
$q1_a7 = ['a' => 1, 'b' => 2, 'c' => 3]; $q1_s7 = [];
array_walk($q1_a7, function($q1_v, $q1_k) use (&$q1_a7, &$q1_s7) { $q1_s7[] = "$q1_k:$q1_v"; if ($q1_k === 'a') { unset($q1_a7['b']); $q1_a7['b'] = 9; } });
echo "readd_next=", implode(',', $q1_s7), "\n";
$q1_a8 = [1, 2, 3];
try {
    array_walk($q1_a8, function($q1_v, $q1_k) use (&$q1_a8) { if ($q1_k === 0) $q1_a8 = "not_an_array"; });
    echo "replace_non_arr: OK\n";
} catch (Throwable $q1_e) {
    echo "replace_non_arr: ", get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n";
}
$q1_a9 = [1, 2, 3]; $q1_s9 = []; $q1_once = false;
array_walk($q1_a9, function($q1_v, $q1_k) use (&$q1_a9, &$q1_s9, &$q1_once) { $q1_s9[] = "$q1_k:$q1_v"; if (!$q1_once) { $q1_once = true; $q1_x = [7, 8, 9]; next($q1_x); $q1_a9 = $q1_x; } });
echo "replace_ptr=", implode(',', $q1_s9), "\n";
$q1_a10 = [1, 2, 3]; $q1_s10 = []; $q1_b10 = null;
array_walk($q1_a10, function($q1_v, $q1_k) use (&$q1_a10, &$q1_s10, &$q1_b10) { $q1_s10[] = "$q1_k:$q1_v"; if ($q1_k === 0) { $q1_b10 = $q1_a10; unset($q1_a10[1]); } });
echo "cow_unset=", implode(',', $q1_s10), "|", implode(',', $q1_a10), "|", implode(',', $q1_b10), "\n";
$q1_a11 = [1, 2, 3]; $q1_s11 = [];
array_walk($q1_a11, function(&$q1_v, $q1_k) use (&$q1_a11, &$q1_s11) { $q1_s11[] = "$q1_k:$q1_v"; $q1_v *= 10; if ($q1_k === 2) { $q1_a11[] = 4; } });
echo "ref_append_end=", implode(',', $q1_s11), "|", implode(',', $q1_a11), "\n";
$q1_a12 = [1, 2, 3]; $q1_s12 = []; $q1_b12 = null;
array_walk($q1_a12, function(&$q1_v, $q1_k) use (&$q1_a12, &$q1_s12, &$q1_b12) { $q1_s12[] = "$q1_k:$q1_v"; if ($q1_k === 0) { $q1_b12 = $q1_a12; } $q1_v = $q1_v + 100; });
echo "ref_shared=", implode(',', $q1_s12), "|", implode(',', $q1_a12), "|", implode(',', $q1_b12), "\n";
$q1_a13 = ['x' => 1, 'y' => 2, 'z' => 3]; $q1_s13 = [];
array_walk($q1_a13, function($q1_v, $q1_k) use (&$q1_a13, &$q1_s13) { $q1_s13[] = "$q1_k:$q1_v"; if ($q1_k === 'x') { array_pop($q1_a13); } });
echo "pop=", implode(',', $q1_s13), "\n";
$q1_a14 = [1, 2, 3]; $q1_s14 = [];
array_walk($q1_a14, function($q1_v, $q1_k) use (&$q1_a14, &$q1_s14) { $q1_s14[] = "$q1_k:$q1_v"; if ($q1_k === 1) { array_shift($q1_a14); } });
echo "shift=", implode(',', $q1_s14), "|", implode(',', $q1_a14), "\n";
$q1_a15 = [1, 2, 3]; $q1_s15 = []; $q1_b15 = null;
array_walk($q1_a15, function($q1_v, $q1_k) use (&$q1_a15, &$q1_s15, &$q1_b15) { $q1_s15[] = "$q1_k:$q1_v"; if ($q1_k === 0) { $q1_b15 = $q1_a15; $q1_b15[] = 5; $q1_a15 = $q1_b15; } });
echo "cow_swap=", implode(',', $q1_s15), "\n";
$q1_a16 = ['p' => 1, 'q' => 2]; $q1_s16 = [];
array_walk($q1_a16, function($q1_v, $q1_k, $q1_extra) use (&$q1_a16, &$q1_s16) { $q1_s16[] = "$q1_k:$q1_v:$q1_extra"; if ($q1_k === 'p') { $q1_a16['r'] = 3; } }, 'X');
echo "extra=", implode(',', $q1_s16), "\n";
