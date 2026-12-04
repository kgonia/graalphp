<?php
function trap(string $label, callable $fn) {
    $msg = null;
    try {
        $res = $fn();
    } catch (Throwable $e) {
        $msg = get_class($e) . ": " . $e->getMessage();
        unset($e);
    }
    if ($msg !== null) {
        echo "$label => THROW $msg\n";
    } else {
        echo "$label => $res\n";
    }
}

class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
    public function __toString(): string { return "D({$this->tag})"; }
}

// =====================================================================
// N1: call_user_func with self::, static::, parent:: relative callables
// =====================================================================
class A {
    static function sm($a) { return "A::sm:$a:" . static::class; }
    static function onlyA($a) { return "A::onlyA:$a:" . static::class; }
    private static function priv($a) { return "A::priv:$a:" . static::class; }
    function inst($a) { return "A::inst:$a:" . static::class . ":" . get_class($this); }

    function runInA() {
        echo "self-str: " . call_user_func('self::sm', 'x') . "\n";
        echo "self-arr: " . call_user_func(['self', 'sm'], 'x') . "\n";
        echo "static-str: " . call_user_func('static::sm', 'x') . "\n";
        echo "static-arr: " . call_user_func(['static', 'sm'], 'x') . "\n";
        echo "self-onlyA: " . call_user_func('self::onlyA', 'x') . "\n";
        echo "static-onlyA: " . call_user_func('static::onlyA', 'x') . "\n";
        echo "self-priv: " . call_user_func('self::priv', 'x') . "\n";
        echo "static-priv: " . call_user_func('static::priv', 'x') . "\n";
        echo "case-self: " . call_user_func('SELF::sm', 'x') . "\n";
        echo "case-static: " . call_user_func(['Static', 'sm'], 'x') . "\n";
        echo "named-static: " . call_user_func('static::sm', a: 'y') . "\n";
        echo "named-self: " . call_user_func(['self', 'sm'], a: 'w') . "\n";
        echo "self-inst: " . call_user_func('self::inst', 'x') . "\n";
        echo "named-dtor: " . call_user_func('static::sm', a: new D('n1-ok')) . "\n";
        trap("no-parent", fn() => call_user_func('parent::sm', a: new D('n1-noparent')));
        trap("self-nope", fn() => call_user_func('self::nope', a: new D('n1-nope')));
    }

    static function runStaticInA() {
        echo "s-self-str: " . call_user_func('self::sm', 'x') . "\n";
        echo "s-static-str: " . call_user_func('static::sm', 'x') . "\n";
        echo "s-static-arr: " . call_user_func(['static', 'sm'], 'x') . "\n";
        echo "s-named-static: " . call_user_func('static::sm', a: 'y') . "\n";
        trap("s-self-inst", fn() => call_user_func('self::inst', 'x'));
    }
}

class B extends A {
    static function sm($a) { return "B::sm:$a:" . static::class; }
    function inst($a) { return "B::inst:$a:" . static::class . ":" . get_class($this); }

    function runInB() {
        echo "parent-str: " . call_user_func('parent::sm', 'x') . "\n";
        echo "parent-arr: " . call_user_func(['parent', 'sm'], 'x') . "\n";
        echo "case-parent: " . call_user_func('PARENT::sm', 'x') . "\n";
        echo "named-parent: " . call_user_func('parent::sm', a: 'z') . "\n";
        echo "parent-onlyA: " . call_user_func('parent::onlyA', 'x') . "\n";
        echo "parent-inst: " . call_user_func('parent::inst', 'x') . "\n";
        echo "b-self-str: " . call_user_func('self::sm', 'x') . "\n";
        echo "b-static-str: " . call_user_func('static::sm', 'x') . "\n";
    }

    static function runStaticInB() {
        echo "sb-parent-str: " . call_user_func('parent::sm', 'x') . "\n";
        echo "sb-parent-arr: " . call_user_func(['parent', 'sm'], 'x') . "\n";
        echo "sb-named-parent: " . call_user_func('parent::sm', a: 'z') . "\n";
    }
}

class C extends B {}

class MagicRel {
    function __call($n, $a) { return "mcall:$n:" . implode(',', $a); }
    static function __callStatic($n, $a) { return "mstatic:$n:" . static::class . ":" . implode(',', $a); }
    function callMagic() {
        echo "magic-inst: " . call_user_func('self::dyn', 'k') . "\n";
    }
    static function callMagicStatic() {
        echo "magic-static: " . call_user_func('static::dyn', 'k') . "\n";
    }
}
class MagicRelSub extends MagicRel {}

echo "=== N1: new A ===\n";
(new A())->runInA();
echo "=== N1: new B -> runInA ===\n";
(new B())->runInA();
echo "=== N1: A::runStaticInA ===\n";
A::runStaticInA();
echo "=== N1: B::runStaticInA ===\n";
B::runStaticInA();
echo "=== N1: new B -> runInB ===\n";
(new B())->runInB();
echo "=== N1: new C -> runInB ===\n";
(new C())->runInB();
echo "=== N1: C::runStaticInB ===\n";
C::runStaticInB();
echo "=== N1: magic ===\n";
(new MagicRelSub())->callMagic();
MagicRelSub::callMagicStatic();
echo "=== N1: outside class ===\n";
trap("out-self", fn() => call_user_func('self::sm', 'x'));
trap("out-static", fn() => call_user_func('static::sm', 'x'));
trap("out-parent", fn() => call_user_func('parent::sm', 'x'));
trap("out-self-arr", fn() => call_user_func(['self', 'sm'], 'x'));

// =====================================================================
// N2: 4-arg, 6-arg, 8-arg named calls at budget 220 & 7500
// =====================================================================
function g4($a, $b, $c = 0, $d = 0) { return "$a,$b,$c,$d"; }
function g6($a, $b, $c = 0, $d = 0, $e = 0, $f = 0) { return "$a,$b,$c,$d,$e,$f"; }
function g8($a, $b, $c, $d, $e = 'E', $f = 'F', ...$more) {
    $rest = [];
    foreach ($more as $k => $v) $rest[] = "$k=$v";
    return "$a,$b,$c,$d,$e,$f|" . implode(';', $rest);
}

class N2Obj {
    public string $tag;
    public function __construct($a = 0, $b = 0, $c = 0, $d = 0) {
        $this->tag = "C:$a,$b,$c,$d";
    }
    public function m($a, $b, $c = 0, $d = 0) {
        return "{$this->tag}|M:$a,$b,$c,$d";
    }
    public static function sm($a, $b, $c = 0, $d = 0) {
        return "S:$a,$b,$c,$d";
    }
}

function call4AllNamed($a, $b, $c, $d) { return g4(a: $a, b: $b, c: $c, d: $d); }
function call4Mixed($a, $b, $c, $d) { return g4($a, $b, d: $d, c: $c); }
function call6Named($a, $b, $c, $d, $e, $f) { return g6(f: $f, e: $e, d: $d, c: $c, b: $b, a: $a); }
function call8Named($a, $b, $c, $d, $e, $f, $g, $h) {
    return g8(h: $h, g: $g, f: $f, e: $e, d: $d, c: $c, b: $b, a: $a);
}
function callMethodMixed($o, $a, $b, $c, $d) { return $o->m($a, $b, d: $d, c: $c); }
function callMethodNamed($o, $a, $b, $c, $d) { return $o->m(d: $d, c: $c, b: $b, a: $a); }
function callStaticNamed($a, $b, $c, $d) { return N2Obj::sm(d: $d, c: $c, b: $b, a: $a); }
function callCtorNamed($a, $b, $c, $d) { return (new N2Obj(a: $a, b: $b, c: $c, d: $d))->tag; }
function callCtorReversed($a, $b, $c, $d) { return (new N2Obj(d: $d, c: $c, b: $b, a: $a))->tag; }

function boom4() { throw new RuntimeException("arg-boom"); }
function call4ThrowMid() {
    return g4(a: new D('mid-a'), b: new D('mid-b'), c: boom4(), d: new D('mid-d'));
}

echo "=== N2: named args ===\n";
echo "g4-named: " . call4AllNamed(1, 2, 3, 4) . "\n";
echo "g4-mixed: " . call4Mixed(1, 2, 3, 4) . "\n";
echo "g6-named: " . call6Named(1, 2, 3, 4, 5, 6) . "\n";
echo "g8-named: " . call8Named('a', 'b', 'c', 'd', 'e', 'f', 'g', 'h') . "\n";
$o = new N2Obj(a: 10, b: 20, c: 30, d: 40);
echo "m-mixed: " . callMethodMixed($o, 1, 2, 3, 4) . "\n";
echo "m-named: " . callMethodNamed($o, 5, 6, 7, 8) . "\n";
echo "s-named: " . callStaticNamed('w', 'x', 'y', 'z') . "\n";
echo "c-named: " . callCtorNamed(11, 22, 33, 44) . "\n";
echo "c-rev: " . callCtorReversed(11, 22, 33, 44) . "\n";
trap("g4-throw-mid", fn() => call4ThrowMid());
echo "done\n";
