<?php
error_reporting(E_ALL);

function &g_ref() {
    static $s = 1;
    return $s;
}
class KRef {
    public static function &s() {
        static $v = 0;
        return $v;
    }
}
function bump_ref(&$x) { $x += 10; }

enum Shape { case Ci; case Sq; }
enum Suit: string { case H = 'h'; case S = 's'; }
enum Num: int { case One = 1; case Two = 2; }
enum WeakI: int { case Zero = 0; case One = 1; }
enum WeakS: string { case Empty = ''; case A = '1'; }
enum WeakS0: string { case Zero = '0'; case A = '1'; }
class Stringy { public function __toString(): string { return '1'; } }

class Box {
    public function __construct(public int $id) { echo "Box ctor {$this->id}\n"; }
    public function __destruct() { echo "Box dtor {$this->id}\n"; }
}
class Node {
    public function __construct(public $v) {}
    public function __destruct() { echo "Node dtor\n"; }
}
class PrivCtor {
    private function __construct(public $x) {}
    public function __destruct() { echo "PrivCtor dtor\n"; }
}
class PropA {
    public function __construct(public int $x) { echo "PropA ctor {$this->x}\n"; }
    public function __destruct() { echo "PropA dtor {$this->x}\n"; }
}

function cnMissing($b = new MissingClass(new Box(1))) { return $b; }
function cnNested($b = new Node(new Node(2))) {
    echo 'outer<inner: ' . (spl_object_id($b) < spl_object_id($b->v) ? 'true' : 'false') . "\n";
    var_dump($b);
}
function cnPriv($b = new PrivCtor(new Box(2))) { return $b; }
function cnArgThrow($b = new Node(new Box(3), new MissingClass())) { return $b; }
const CONST_NODE = new Node(new Node(4));

function pDefProp($v = (new PropA(7))->x) { return $v; }
function pDefNullsafe($v = (new PropA(8))?->x) { return $v; }
function pDefNested($v = [(new PropA(9))->x]) { return $v; }
function pDefEnum($v = Shape::Ci->name) { return $v; }
function pDefNull($v = (null)?->x) { return $v; }

function test_p1_1() {
    echo "=== P1-1: returnRef through internal callables ===\n";
    $cuf = 'call_user_func';
    $r1 = &$cuf('g_ref');
    $r1 = 100;
    var_dump(g_ref());

    $r2 = &array_filter([1], 'g_ref');
    $r2[0] = 200;
    var_dump(g_ref());

    $r3 = &$cuf([KRef::class, 's']);
    $r3 = 9;
    var_dump(KRef::s());

    bump_ref($cuf('g_ref'));
    var_dump(g_ref());

    $r4 = &g_ref();
    $r4 = 5;
    var_dump(g_ref());
}

function test_p1_2() {
    echo "=== P1-2: Enum ordering comparisons ===\n";
    foreach ([
        'Ci==Ci' => Shape::Ci == Shape::Ci,
        'Ci===Ci' => Shape::Ci === Shape::Ci,
        'Ci!=Sq' => Shape::Ci != Shape::Sq,
        'Ci!==Sq' => Shape::Ci !== Shape::Sq,
        'Ci<=>Sq' => Shape::Ci <=> Shape::Sq,
        'Sq<=>Ci' => Shape::Sq <=> Shape::Ci,
        'Ci<=>Ci' => Shape::Ci <=> Shape::Ci,
        'H<S' => Suit::H < Suit::S,
        'H>S' => Suit::H > Suit::S,
        'H<=S' => Suit::H <= Suit::S,
        'H>=S' => Suit::H >= Suit::S,
        'H<=H' => Suit::H <= Suit::H,
        'H>=H' => Suit::H >= Suit::H,
        '1<2' => Num::One < Num::Two,
        '1<=>2' => Num::One <=> Num::Two,
        'Ci==1' => Shape::Ci == 1,
        'Ci<=>1' => Shape::Ci <=> 1,
        '1<=>Ci' => 1 <=> Shape::Ci,
        'Ci=="Ci"' => Shape::Ci == 'Ci',
        'Ci<=>"Ci"' => Shape::Ci <=> 'Ci',
        'Ci==true' => Shape::Ci == true,
        'Ci==false' => Shape::Ci == false,
        'false<Ci' => false < Shape::Ci,
        'null<Ci' => null < Shape::Ci,
        'Ci<=>Num' => Shape::Ci <=> Num::One,
        'Ci<=>std' => Shape::Ci <=> new stdClass(),
        'Ci<=>arr' => Shape::Ci <=> [],
    ] as $label => $val) {
        echo "$label: ";
        var_dump($val);
    }
}

function test_p1_3() {
    echo "=== P1-3: var_export and print_r of enums ===\n";
    echo var_export(Suit::S, true), "\n";
    echo var_export(Shape::Ci, true), "\n";
    echo var_export([Shape::Sq, 'k' => Suit::H, 'n' => [Num::One]], true), "\n";
    $holder = new stdClass();
    $holder->shape = Shape::Sq;
    $holder->suit = Suit::S;
    echo var_export($holder, true), "\n";
    print_r(Suit::H);
    print_r(Num::One);
    print_r(Shape::Ci);
    print_r([Shape::Ci, Suit::H]);
}

function test_p1_4_p2_5() {
    echo "=== P1-4 & P2-5: pow overflow digits and edge cases ===\n";
    $powCases = [
        [3, 99], [5, 33], [7, 63], [11, 20], [11, 39], [6, 99],
        [-3, 99], [-5, 33], [-11, 20],
        [-2, 63], [-2, 62], [2, 62], [2, 63],
        [PHP_INT_MIN, 1], [PHP_INT_MIN, 2], [PHP_INT_MAX, 1], [PHP_INT_MAX, 2],
        [-0.0, -1], [-0.0, -2], [-0.0, -1.5], [0.0, -1], [0, -1],
        [1, NAN], [1.0, NAN], [-1, NAN], [-1.0, NAN],
        [1, INF], [1, -INF], [1.0, INF], [1.0, -INF],
        [-1, INF], [-1, -INF], [-1.0, INF], [-1.0, -INF],
        [NAN, 0], [NAN, 0.0], [0, 0], [0.0, 0], [-0.0, 0],
    ];
    foreach ($powCases as $idx => [$a, $b]) {
        echo "p$idx: ";
        var_dump($a ** $b);
    }
}

function test_p1_5() {
    echo "=== P1-5: from/tryFrom weak-mode coercion ===\n";
    $coercionVals = [
        'null' => null, 'false' => false, 'true' => true,
        'flt1.0' => 1.0, 'flt1.5' => 1.5, 'flt0.0' => 0.0,
        'strEmpty' => '', 'str0' => '0', 'str1' => '1', 'str1.5' => '1.5',
        'nan' => NAN, 'inf' => INF, 'big' => 1e30,
        'stringy' => new Stringy(), 'arr' => [],
    ];
    foreach (['WeakI', 'WeakS', 'WeakS0'] as $enumCls) {
        foreach (['from', 'tryFrom'] as $method) {
            foreach ($coercionVals as $label => $v) {
                try {
                    $res = $enumCls::$method($v);
                    echo "$enumCls::$method($label) => " . ($res === null ? 'null' : $res->name) . "\n";
                } catch (Throwable $e) {
                    echo "$enumCls::$method($label) => " . get_class($e) . ': ' . $e->getMessage() . "\n";
                }
            }
        }
    }
}

function test_p2_2_to_p2_4() {
    echo "=== P2-2: Match error for enums ===\n";
    try {
        match (Shape::Ci) {
            Shape::Sq => 'sq',
        };
    } catch (UnhandledMatchError $e) {
        echo get_class($e) . ': ' . $e->getMessage() . "\n";
    }

    echo "=== P2-3: Constant-expression new order ===\n";
    try { cnMissing(); } catch (Throwable $e) { echo 'cnMissing: ' . $e->getMessage() . "\n"; }
    cnNested();
    try { cnPriv(); } catch (Throwable $e) { echo 'cnPriv: ' . $e->getMessage() . "\n"; }
    try { cnArgThrow(); } catch (Throwable $e) { echo 'cnArgThrow: ' . $e->getMessage() . "\n"; }
    echo 'const outer<inner: ' . (spl_object_id(CONST_NODE) < spl_object_id(CONST_NODE->v) ? 'true' : 'false') . "\n";

    echo "=== P2-4: Property fetch in parameter defaults ===\n";
    try { pDefProp(); } catch (Throwable $e) { echo 'pDefProp: ' . get_class($e) . ': ' . $e->getMessage() . "\n"; }
    try { pDefNullsafe(); } catch (Throwable $e) { echo 'pDefNullsafe: ' . get_class($e) . ': ' . $e->getMessage() . "\n"; }
    try { pDefNested(); } catch (Throwable $e) { echo 'pDefNested: ' . get_class($e) . ': ' . $e->getMessage() . "\n"; }
    echo 'pDefEnum: ' . pDefEnum() . "\n";
    var_dump(pDefNull());
}

test_p1_1();
test_p1_2();
test_p1_3();
test_p1_4_p2_5();
test_p1_5();
test_p2_2_to_p2_4();
