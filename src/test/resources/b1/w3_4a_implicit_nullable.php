<?php
class X { public $v = 'x'; }
interface I {
    public function accept(?X $a = null);
    public function imp(X $a = null);
}
abstract class Abs {
    abstract public function absMethod(int $a = null);
}
trait Tr {
    public function trMethod(string $s = null) { return $s; }
}
class Impl extends Abs implements I {
    use Tr;
    public function accept(X $a = null) { return $a === null ? 'null' : $a->v; }
    public function imp(?X $a = null) { return $a === null ? 'null' : $a->v; }
    public function absMethod(?int $a = null) { return $a; }
    public function __construct(array $arr = null) { echo "ctor:", ($arr === null ? 'null' : count($arr)), "\n"; }
    public static function sm(float $f = null) { return $f; }
}
class ParentOpt {
    public function widen(int $a = 0) { return $a; }
    public function keep(int $a = null) { return $a; }
}
class ChildOpt extends ParentOpt {
    public function widen(int $a = null) { return $a; }
    public function keep(?int $a = 0) { return $a; }
}
function fnClass(X $a = null) { return $a === null ? 'null' : $a->v; }
function fnScalars(int $i = null, string $s = NULL, bool $b = \null, callable $c = null, iterable $it = null, object $o = null) {
    return [$i, $s, $b, $c, $it, $o];
}
function fnUnion(string|int $u = null) { return $u; }
function fnExplicit(?X $a = null, X|null $b = null, mixed $m = null, null $n = null) { return 'explicit'; }

echo "start\n";
var_dump(fnClass(), fnClass(null), fnClass(new X));
var_dump(fnScalars(), fnScalars(null, null, null, null, null, null));
var_dump(fnUnion(), fnUnion(null), fnUnion('hi'));
var_dump(fnExplicit());

$obj = new Impl();
$obj2 = new Impl(null);
var_dump($obj->accept(), $obj->accept(null), $obj->accept(new X));
var_dump($obj->imp(), $obj->imp(null));
var_dump($obj->absMethod(), $obj->absMethod(null));
var_dump($obj->trMethod(), $obj->trMethod(null));
var_dump(Impl::sm(), Impl::sm(null));

$ch = new ChildOpt();
var_dump($ch->widen(), $ch->widen(null), $ch->keep(), $ch->keep(null));

$cl = function (X $a = null) { return $a === null ? 'cl-null' : $a->v; };
var_dump($cl(), $cl(null), $cl(new X));
$ar = fn (int $a = null) => $a;
var_dump($ar(), $ar(null), $ar(7));

try { fnClass('bad'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { fnScalars(1, 'a', true, 'strlen', 123); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { fnUnion([]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
