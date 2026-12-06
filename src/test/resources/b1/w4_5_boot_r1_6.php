<?php
// W4-5 Laravel boot review R1 (P0-1..P0-5, P1-1..P1-8) reproducers at top level, variables prefixed per part: p1_iscallable, p0_destr
// ---- p1_iscallable
error_reporting(E_ALL & ~E_DEPRECATED);
$q0_cl = fn() => 1;
$q0_n = '';
echo "cl_arr=", (is_callable([$q0_cl, '__invoke'], false, $q0_n) ? 'T' : 'F'), ":$q0_n\n";
$q0_n = '';
echo "cl_arr_syn=", (is_callable([$q0_cl, '__invoke'], true, $q0_n) ? 'T' : 'F'), ":$q0_n\n";
$q0_n = '';
echo "cl_arr_other=", (is_callable([$q0_cl, 'bind'], false, $q0_n) ? 'T' : 'F'), ":$q0_n\n";
$q0_n = '';
echo "cl_arr_call=", (is_callable([$q0_cl, 'call'], false, $q0_n) ? 'T' : 'F'), ":$q0_n\n";
$q0_n = '';
echo "cl_str=", (is_callable('Closure::__invoke', false, $q0_n) ? 'T' : 'F'), ":$q0_n\n";
echo "cl_call=", call_user_func([$q0_cl, '__invoke']), "\n";

class Base { public static function f() {} protected function g() {} }
class Sub extends Base {
    private static function p() {}
    public function run() {
        foreach ([['self', 'p'], 'self::p', 'static::f', ['parent', 'f'], 'parent::f', ['static', 'p'], 'self::nope', ['parent', 'g'], [$this, 'parent::g'], [$this, 'self::p'], ['Sub', 'parent::f'], 'SELF::p', ['Self', 'p']] as $q0_i => $q0_c) {
            $q0_cn = '';
            echo "rel$q0_i=", (is_callable($q0_c, false, $q0_cn) ? 'T' : 'F'), ":$q0_cn\n";
        }
    }
    public static function srun() {
        foreach ([['self', 'p'], 'static::f', 'parent::f'] as $q0_i => $q0_c) {
            $q0_cn = '';
            echo "srel$q0_i=", (is_callable($q0_c, false, $q0_cn) ? 'T' : 'F'), ":$q0_cn\n";
        }
    }
}
(new Sub())->run();
Sub::srun();
foreach ([['self', 'f'], 'self::f', 'static::f', 'parent::f'] as $q0_i => $q0_c) {
    $q0_cn = '';
    echo "top$q0_i=", (is_callable($q0_c, false, $q0_cn) ? 'T' : 'F'), ":$q0_cn\n";
}
function freef() { foreach (['self::f'] as $q0_c) { $q0_cn = ''; echo "fn=", (is_callable($q0_c, false, $q0_cn) ? 'T' : 'F'), ":$q0_cn\n"; } }
freef();
// ---- p0_destr
function logRhs(string $q1_tag, $q1_val) { echo "eval:$q1_tag\n"; return $q1_val; }
$q1_obj = new stdClass();
$q1_obj->a = 'orig';
$q1_obj->{([$q1_k1, $q1_k2] = logRhs('key', ['a', 'b']))[0]} = logRhs('val', 'NEW');
echo "prop_res=", $q1_obj->a, " k1=$q1_k1 k2=$q1_k2\n";
$q1_arr = [];
$q1_arr[([$q1_k3] = logRhs('key2', ['q']))[0]] = logRhs('val2', 'V');
echo "dim_res=", json_encode($q1_arr), " k3=$q1_k3\n";
$q1_o2 = new stdClass();
$q1_o2->{([$q1_k4] = logRhs('key3', ['z']))[0]} .= logRhs('val3', 'w');
echo "compound=", json_encode($q1_o2), "\n";
class S { public static $p = []; }
S::$p[([$q1_k5] = logRhs('key4', ['s']))[0]] = logRhs('val4', 4);
echo "static=", json_encode(S::$p), "\n";
