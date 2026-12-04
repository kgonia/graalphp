<?php
function j($v) { return json_encode($v); }
function trap(string $label, callable $fn) {
    try {
        echo "$label => " . j($fn()) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

function add($a, $b = 10) { return $a + $b; }

class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
    public function tag() { return "D:" . $this->tag; }
}

class Base {
    protected string $prefix = "Base";
    public function who() { return $this->prefix . ":" . static::class; }
    private function secret($x) { return "secret:" . $this->prefix . ":" . $x; }
    public function exportSecret() { return $this->secret(...); }
    public static function swho() { return "S:" . static::class; }
    public function getSelf() { return self::swho(...); }
    public function getStatic() { return static::swho(...); }
    public function inst($x) { return "inst:$x"; }
}
class Child extends Base {
    protected string $prefix = "Child";
    public function who() { return "ChildOver:" . static::class; }
    public function getParent() { return parent::who(...); }
    public static function swho() { return "ChildS:" . static::class; }
    public function getParentStatic() { return parent::swho(...); }
}
class Invokable {
    public string $p;
    public function __construct(string $p) { $this->p = $p; }
    public function __invoke($a, $b = "!") { return $this->p . ":" . $a . $b; }
}
class Magic {
    public function __call($name, $args) { return ["mc:$name", $args]; }
    public static function __callStatic($name, $args) { return ["mcs:$name", $args]; }
}

// 1. Builtin & user functions
$fLen = strlen(...);
$fAdd = add(...);
$fAbs = \abs(...);
echo "is-closure => " . j([$fLen instanceof Closure, is_callable($fLen), $fAdd instanceof Closure]) . "\n";
echo "calls => " . j([$fLen("hello"), $fAdd(3, 4), $fAdd(b: 5, a: 2), $fAbs(-9)]) . "\n";

// 2. Instance, dynamic, static, dynamic-static
$c = new Child();
$m1 = $c->who(...);
$mn = "who";
$m2 = $c->$mn(...);
$s1 = Base::swho(...);
$sm = "swho";
$s2 = Child::$sm(...);
$cn = Child::class;
$s3 = $cn::swho(...);
$s4 = $cn::$sm(...);
echo "methods => " . j([$m1(), $m2(), $s1(), $s2(), $s3(), $s4()]) . "\n";

// 3. self / parent / static + LSB + private scope
$pWho = $c->getParent();
$pStat = $c->getParentStatic();
$selfFn = $c->getSelf();
$statFn = $c->getStatic();
$secFn = $c->exportSecret();
echo "scope => " . j([$pWho(), $pStat(), $selfFn(), $statFn(), $secFn(7)]) . "\n";

// 4. Static method via object
$statViaObj = $c->swho(...);
echo "stat-via-obj => " . j($statViaObj()) . "\n";

// 5. $fn(...) on Closure, invokable, string, array
$orig = fn($x) => $x * 2;
$same1 = $orig(...);
$same2 = $orig->__invoke(...);
echo "closure-id => " . j([$same1 === $orig, $same2 === $orig, $same1(6)]) . "\n";

$inv = new Invokable("INV");
$invFn = $inv(...);
$invM = $inv->__invoke(...);
echo "invokable => " . j([$invFn instanceof Closure, $invFn(b: "?", a: "hi"), $invM("ok")]) . "\n";

$strFn = "add";
$fromStr = $strFn(...);
$arrCb = [$c, "who"];
$fromArr = $arrCb(...);
$statStr = "Child::swho";
$fromStatStr = $statStr(...);
echo "dyn-cb => " . j([$fromStr(1, 2), $fromArr(), $fromStatStr()]) . "\n";

// 6. __call and __callStatic
$mg = new Magic();
$mc = $mg->ghost(...);
$mcs = Magic::sghost(...);
echo "magic => " . j([$mc(1, k: 2), $mcs(3, z: 4)]) . "\n";

// 7. var_dump of fake closures
echo "--- var_dump ---\n";
var_dump(strlen(...));
var_dump(add(...));
var_dump($c->who(...));
var_dump(Base::swho(...));
var_dump($mg->ghost(...));

// 8. Errors
trap("err-undef-fn", fn() => no_such_func_xyz(...));
$notObj = 123;
trap("err-non-obj", fn() => $notObj->foo(...));
trap("err-undef-meth", fn() => $c->nope(...));
trap("err-priv-out", fn() => $c->secret(...));
$badCb = 42;
trap("err-bad-cb", fn() => $badCb(...));
trap("err-nonstatic", fn() => Base::inst(...));

// 9. D17 bound $this lifetime
echo "--- D17 bound this ---\n";
$bound = (new D("alive"))->tag(...);
echo "before-call\n";
echo "called => " . $bound() . "\n";
$bound = null;
echo "after-drop\n";
