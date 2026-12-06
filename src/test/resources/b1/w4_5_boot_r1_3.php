<?php
// W4-5 Laravel boot review R1 (P0-1..P0-5, P1-1..P1-8) reproducers at top level, variables prefixed per part: p1_wmiter, p1_wmnull
// ---- p1_wmiter
class Obj { public function __construct(public string $n) {} }
$q0_wm = new WeakMap();
$q0_i1 = new Obj('i1'); $q0_i2 = new Obj('i2'); $q0_i3 = new Obj('i3'); $q0_i4 = new Obj('i4');
$q0_wm[$q0_i1] = 10; $q0_wm[$q0_i2] = 20; $q0_wm[$q0_i3] = 30;
$q0_seen = [];
foreach ($q0_wm as $q0_k => $q0_v) {
    $q0_seen[] = $q0_k->n . '=' . $q0_v;
    if ($q0_k === $q0_i1) { unset($q0_wm[$q0_i2]); $q0_wm[$q0_i4] = 40; }
}
echo "iter=", implode(',', $q0_seen), "\n";

$q0_wm2 = new WeakMap(); $q0_wm2[$q0_i1] = 1; $q0_wm2[$q0_i2] = 2;
try {
    foreach ($q0_wm2 as $q0_k => &$q0_v) { $q0_v *= 10; }
    unset($q0_v);
    echo "byref=", $q0_wm2[$q0_i1], ",", $q0_wm2[$q0_i2], "\n";
} catch (Throwable $q0_e) {
    echo "byref=", get_class($q0_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q0_e->getMessage()), "\n";
}
$q0_wm3 = new WeakMap(); $q0_wm3[$q0_i1] = 'a'; $q0_wm3[$q0_i2] = 'b';
foreach ($q0_wm3 as $q0_k => &$q0_v) { $q0_v .= '!'; if ($q0_k === $q0_i1) $q0_wm3[$q0_i3] = 'c'; }
unset($q0_v);
echo "byref_ins=", $q0_wm3[$q0_i1], ",", $q0_wm3[$q0_i2], ",", $q0_wm3[$q0_i3], "\n";
$q0_seen = [];
foreach ($q0_wm3 as $q0_k => $q0_v) { $q0_seen[] = $q0_k->n; if ($q0_k === $q0_i1) unset($q0_wm3[$q0_i1]); }
echo "unset_cur=", implode(',', $q0_seen), " cnt=", count($q0_wm3), "\n";
$q0_wm4 = new WeakMap(); $q0_wm4[$q0_i1] = 1; $q0_wm4[$q0_i2] = 2; $q0_wm4[$q0_i3] = 3;
$q0_seen = [];
foreach ($q0_wm4 as $q0_k => $q0_v) { $q0_seen[] = $q0_k->n; if ($q0_k === $q0_i1) { unset($q0_wm4[$q0_i2]); $q0_wm4[$q0_i2] = 22; } }
echo "readd=", implode(',', $q0_seen), "\n";
$q0_wm5 = new WeakMap(); $q0_wm5[$q0_i1] = 1; $q0_wm5[$q0_i2] = 2;
$q0_seen = [];
foreach ($q0_wm5 as $q0_k => $q0_v) { foreach ($q0_wm5 as $q0_k2 => $q0_v2) { $q0_seen[] = $q0_k->n . $q0_k2->n; } }
echo "nested=", implode(',', $q0_seen), "\n";
$q0_t = new Obj('t');
$q0_wm6 = new WeakMap(); $q0_wm6[$q0_t] = 1; $q0_wm6[$q0_i1] = 2;
$q0_seen = [];
foreach ($q0_wm6 as $q0_k => $q0_v) { $q0_seen[] = $q0_k->n; if ($q0_k === $q0_t) { unset($q0_k); unset($q0_t); } }
echo "dead=", implode(',', $q0_seen), " cnt=", count($q0_wm6), "\n";
$q0_wm7 = new WeakMap(); $q0_wm7[$q0_i1] = [1];
foreach ($q0_wm7 as $q0_k => &$q0_v) { $q0_v[] = 2; }
unset($q0_v);
echo "byref_arr=", json_encode($q0_wm7[$q0_i1]), "\n";
$q0_wm8 = new WeakMap(); $q0_wm8[$q0_i1] = 5; $q0_r = &$q0_wm8[$q0_i1]; $q0_r = 6; unset($q0_r);
echo "dimref=", $q0_wm8[$q0_i1], "\n";
// ---- p1_wmnull
$q1_wm = new WeakMap();
try { $q1_wm[null] = 1; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { $q1_wm[] = 1; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { echo $q1_wm[null]; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { var_dump(isset($q1_wm[null])); } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { unset($q1_wm[null]); } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { $q1_wm[null][] = 1; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { $q1_wm[][] = 1; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { $q1_wm->offsetSet(null, 1); } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
$q1_n = null;
try { $q1_wm[$q1_n] = 1; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { $q1_wm[null] .= 'x'; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
try { $q1_x = &$q1_wm[null]; } catch (Throwable $q1_e) { echo get_class($q1_e), ": ", preg_replace('/(\w)#\d+/', '$1#N', $q1_e->getMessage()), "\n"; }
