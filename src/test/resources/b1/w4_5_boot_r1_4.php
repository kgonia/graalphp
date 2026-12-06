<?php
// W4-5 Laravel boot review R1 (P0-1..P0-5, P1-1..P1-8) reproducers at top level, variables prefixed per part: p1_wmref, p1_mbval
// ---- p1_wmref
$q0_wm = new WeakMap();
$q0_k1 = new stdClass(); $q0_k2 = new stdClass(); $q0_kMissing = new stdClass();
$q0_wm[$q0_k1] = ['a' => ['b' => 2]];
unset($q0_wm[$q0_k1]['a']['b']);
echo "after_unset=", json_encode($q0_wm[$q0_k1]), "\n";
unset($q0_wm[$q0_k1]['a']);
echo "after_unset1=", json_encode($q0_wm[$q0_k1]), "\n";

$q0_wm[$q0_k2] = 0; $q0_r = 100; $q0_wm[$q0_k2] = &$q0_r;
$q0_cl = clone $q0_wm;
$q0_r = 200;
echo "orig=", $q0_wm[$q0_k2], " cl=", $q0_cl[$q0_k2], "\n";
$q0_cl[$q0_k2] = 300;
echo "orig2=", $q0_wm[$q0_k2], " cl2=", $q0_cl[$q0_k2], " r=", $q0_r, "\n";

try { $q0_wm[$q0_kMissing] += 5; } catch (Throwable $q0_e) { echo "add:", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n"; }
$q0_wm[$q0_k1] = 1;
try { $q0_wm[$q0_k1] += 5; echo "add_ok=", $q0_wm[$q0_k1], "\n"; } catch (Throwable $q0_e) { echo "add2:", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n"; }
try { $q0_wm[$q0_k1] .= 'x'; echo "cat_ok=", $q0_wm[$q0_k1], "\n"; } catch (Throwable $q0_e) { echo "cat:", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n"; }
$q0_wm[$q0_k1] = 6; try { $q0_wm[$q0_k1]++; echo "inc_ok=", $q0_wm[$q0_k1], "\n"; } catch (Throwable $q0_e) { echo "inc:", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n"; }
try { $q0_wm[$q0_kMissing] ??= 7; echo "coal=", $q0_wm[$q0_kMissing], "\n"; } catch (Throwable $q0_e) { echo "coal:", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n"; }
$q0_k3 = new stdClass();
try { $q0_wm[$q0_k3][] = 1; echo "nested_new=", json_encode($q0_wm[$q0_k3] ?? 'none'), "\n"; } catch (Throwable $q0_e) { echo "nested_new:", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n"; }
$q0_k4 = new stdClass(); $q0_wm[$q0_k4] = ['x' => 1];
$q0_wm[$q0_k4]['y'] = 2;
echo "nested_set=", json_encode($q0_wm[$q0_k4]), "\n";
$q0_a = 1; $q0_k5 = new stdClass();
try { $q0_wm[$q0_k5] = &$q0_a; } catch (Throwable $q0_e) { echo "ref5:", get_class($q0_e), ": ", preg_replace('/#\d+/', '#N', preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage())), "\n"; }
$q0_wm[$q0_k5] = 1; $q0_wm[$q0_k5] = &$q0_a; $q0_a = 2; echo "ref5=", $q0_wm[$q0_k5], "\n";
$q0_wm[$q0_k5] = 3; echo "ref5b=", $q0_a, "\n";
unset($q0_wm[$q0_k5]); echo "ref5c=", $q0_a, "\n";
// ---- p1_mbval
foreach ([
    'bad_to_empty'   => fn() => mb_convert_encoding([], 'NO_SUCH'),
    'bad_to_ints'    => fn() => mb_convert_encoding([1, 2], 'NO_SUCH'),
    'bad_from_empty' => fn() => mb_convert_encoding([], 'UTF-8', 'NO_SUCH'),
    'from_empty_arr' => fn() => mb_convert_encoding('a', 'UTF-8', []),
    'from_empty_str' => fn() => mb_convert_encoding('a', 'UTF-8', ''),
    'from_arr_bad'   => fn() => mb_convert_encoding('a', 'UTF-8', ['UTF-8', 'NO_SUCH']),
    'from_list_bad'  => fn() => mb_convert_encoding('a', 'UTF-8', 'UTF-8, NO_SUCH'),
    'from_list_ok'   => fn() => mb_convert_encoding('a', 'UTF-8', 'ASCII, UTF-8'),
    'from_arr_empty_to_bad' => fn() => mb_convert_encoding('a', 'NO_SUCH', []),
    'to_empty'       => fn() => mb_convert_encoding('a', ''),
    'arr_nested'     => fn() => mb_convert_encoding(['x' => ["\xE9"]], 'UTF-8', 'ISO-8859-1'),
    'from_auto'      => fn() => mb_convert_encoding("\xC3\xA9", 'ISO-8859-1', 'auto'),
    'from_arr_int'   => fn() => mb_convert_encoding('a', 'UTF-8', [1]),
] as $q1_k => $q1_fn) {
    try { $q1_r = $q1_fn(); echo "$q1_k: OK ", is_string($q1_r) ? bin2hex($q1_r) : json_encode($q1_r), "\n"; }
    catch (Throwable $q1_e) { echo "$q1_k: ", get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
}
