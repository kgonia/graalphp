<?php
// W4-5 Laravel boot review R1 (P0-1..P0-5, P1-1..P1-8) reproducers at top level, variables prefixed per part: p0_ephemeron, p0_ephemeron2, p0_chain
// ---- p0_ephemeron
class K {
    public function __construct(public string $n) {}
    public function __destruct() { echo "kdtor:", $this->n, "\n"; }
}
#[AllowDynamicProperties]
class D {
    public function __construct(public string $t) {}
    public function __destruct() { echo "dtor:", $this->t, "\n"; }
}
$q0_wm1 = new WeakMap();
$q0_k1 = new K('cyc');
$q0_wm1[$q0_k1] = $q0_k1;
unset($q0_k1);
echo "before=", count($q0_wm1), " collected=", gc_collect_cycles(), " after=", count($q0_wm1), "\n";
$q0_wm2 = new WeakMap();
$q0_k2 = new K('ind');
$q0_v2 = new D('val_ind');
$q0_v2->extra = $q0_k2;
$q0_wm2[$q0_k2] = $q0_v2;
unset($q0_k2, $q0_v2);
echo "collected2=", gc_collect_cycles(), " after2=", count($q0_wm2), "\n";
$q0_wm3 = new WeakMap(); $q0_wm4 = new WeakMap();
$q0_a = new K('a'); $q0_b = new K('b');
$q0_wm3[$q0_a] = $q0_b; $q0_wm4[$q0_b] = $q0_a;
unset($q0_a, $q0_b);
echo "collected3=", gc_collect_cycles(), " c3=", count($q0_wm3), " c4=", count($q0_wm4), "\n";
$q0_wm5 = new WeakMap();
$q0_live = new K('live');
$q0_v5 = new D('v5'); $q0_v5->k = $q0_live;
$q0_wm5[$q0_live] = $q0_v5; unset($q0_v5);
echo "collected5=", gc_collect_cycles(), " c5=", count($q0_wm5), "\n";
$q0_wm6 = new WeakMap(); $q0_k6 = new K('k6'); $q0_wm6[$q0_k6] = [$q0_k6, new D('d6')];
unset($q0_k6);
echo "collected6=", gc_collect_cycles(), " c6=", count($q0_wm6), "\n";
$q0_wm7 = new WeakMap(); $q0_k7 = new K('k7'); $q0_wm7[$q0_k7] = $q0_wm7; unset($q0_k7);
unset($q0_wm7);
echo "collected7=", gc_collect_cycles(), "\n";
$q0_wm8 = new WeakMap(); $q0_k8 = new K('k8'); $q0_h8 = new D('h8'); $q0_h8->self = $q0_h8; $q0_h8->k = $q0_k8; $q0_wm8[$q0_k8] = 1; unset($q0_h8, $q0_k8);
echo "collected8=", gc_collect_cycles(), " c8=", count($q0_wm8), "\n";
$q0_wm9 = new WeakMap(); $q0_k9a = new K('k9a'); $q0_k9b = new K('k9b');
$q0_wm9[$q0_k9a] = $q0_k9b; $q0_wm9[$q0_k9b] = $q0_k9a; unset($q0_k9a, $q0_k9b);
echo "collected9=", gc_collect_cycles(), " c9=", count($q0_wm9), "\n";
echo "end\n";
// ---- p0_ephemeron2
class K2 { public function __construct(public string $n) {} public function __destruct() { echo "kdtor:", $this->n, "\n"; } }
#[AllowDynamicProperties] class D2 { public function __construct(public string $t) {} public function __destruct() { echo "dtor:", $this->t, "\n"; } }
// map is its own value, key live
$q1_k = new K2('live1'); $q1_wm = new WeakMap(); $q1_wm[$q1_k] = $q1_wm; unset($q1_wm);
echo "self_map=", gc_collect_cycles(), "\n";
// map garbage through its key's property; key in cycle too
$q1_o = new D2('o'); $q1_wm2 = new WeakMap(); $q1_o->wm = $q1_wm2; $q1_wm2[$q1_o] = $q1_o; unset($q1_o, $q1_wm2);
echo "map_key_cycle=", gc_collect_cycles(), "\n";
// weakreference to a collected key
$q1_k3 = new K2('k3'); $q1_wr = WeakReference::create($q1_k3); $q1_wm3 = new WeakMap(); $q1_wm3[$q1_k3] = $q1_k3; unset($q1_k3);
echo "wr_before=", $q1_wr->get() === null ? 'null' : 'obj', " c=", gc_collect_cycles(), " wr_after=", var_export($q1_wr->get(), true), " cnt=", count($q1_wm3), "\n";
// chain through two maps: value of first is key in second
$q1_wma = new WeakMap(); $q1_wmb = new WeakMap(); $q1_x = new K2('x'); $q1_y = new K2('y');
$q1_wma[$q1_x] = $q1_y; $q1_wmb[$q1_y] = $q1_x; unset($q1_y);
echo "chain_live=", gc_collect_cycles(), " a=", count($q1_wma), " b=", count($q1_wmb), "\n";
unset($q1_x);
echo "chain_dead=", gc_collect_cycles(), " a=", count($q1_wma), " b=", count($q1_wmb), "\n";
// value is a closure capturing key
$q1_wmc = new WeakMap(); $q1_kc = new K2('kc'); $q1_wmc[$q1_kc] = function() use ($q1_kc) { return $q1_kc; }; unset($q1_kc);
echo "closure=", gc_collect_cycles(), " c=", count($q1_wmc), "\n";
// value referencing key by PHP reference
$q1_wmr = new WeakMap(); $q1_kr = new K2('kr'); $q1_arr = [&$q1_kr]; $q1_wmr[$q1_kr] = $q1_arr; unset($q1_arr, $q1_kr);
echo "ref=", gc_collect_cycles(), " c=", count($q1_wmr), "\n";
echo "end\n";
// ---- p0_chain
class ValBomb { public function __destruct() { throw new RuntimeException("val_boom"); } }
class KeyBomb { public function __destruct() { throw new LogicException("key_boom"); } }
$q2_wm = new WeakMap();
$q2_k = new KeyBomb();
$q2_wm[$q2_k] = new ValBomb();
try {
    unset($q2_k);
} catch (Throwable $q2_e) {
    echo "outer:", get_class($q2_e), ":", preg_replace('/(\w)#\d+/', '$1#N', $q2_e->getMessage()), "\n";
    $q2_p = $q2_e->getPrevious();
    echo "prev:", ($q2_p ? get_class($q2_p) . ":" . preg_replace('/(\w)#\d+/', '$1#N', $q2_p->getMessage()) : "NULL"), "\n";
}
class Quiet { }
$q2_wm2 = new WeakMap();
$q2_k2 = new Quiet();
$q2_wm2[$q2_k2] = new ValBomb();
try {
    unset($q2_k2);
} catch (Throwable $q2_e) {
    echo "outer2:", get_class($q2_e), ":", preg_replace('/(\w)#\d+/', '$1#N', $q2_e->getMessage()), " prev=", var_export($q2_e->getPrevious(), true), "\n";
}
echo "count2=", count($q2_wm2), "\n";
