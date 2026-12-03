<?php
class Inner { public $v = 1; function __destruct() { echo "Inner {$this->v} gone\n"; } }
class Box {
    public $inner; public $list = [1, 2]; public $ref; private $secret = 's';
    function __construct() { $this->inner = new Inner; }
    function __clone() { echo "cloning\n"; $this->inner = clone $this->inner; $this->inner->v++; }
}
$a = new Box;
$x = 5; $a->ref = 5;
$b = clone $a;
$b->list[] = 3; $x = 9; $a->ref = 9; $b->ref = 9;
echo count($a->list), count($b->list), " ", $a->ref, $b->ref, " ", $a->inner->v, $b->inner->v, "\n";
var_dump($a == $b, $a === $b, $b instanceof Box);
$a->dyn = 1;
$c = clone $a;
var_dump($c);
unset($b);
echo "after unset\n";
class NoClone { private function __clone() {} public static function copy($o) { return clone $o; } }
$n = new NoClone;
try { clone $n; } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(NoClone::copy($n) instanceof NoClone);
try { clone 5; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { clone new Exception("e"); } catch (Error $e) { echo $e->getMessage(), "\n"; }
class AErr extends Exception {} class BErr extends AErr {} interface Tag {} class CErr extends RuntimeException implements Tag {}
foreach ([new BErr("b"), new CErr("c"), new LogicException("l"), new TypeError("t")] as $ex) {
    try { throw $ex; }
    catch (AErr | Tag $e) { echo "A|Tag ", get_class($e), "\n"; }
    catch (LogicException $e) { echo "Logic ", $e->getMessage(), "\n"; }
    catch (Throwable) { echo "other\n"; }
}
function f(?Box $b = null, Inner|int $i = 0): ?Inner { return $b === null ? null : $b->inner; }
$r = f(new Box); var_dump(f(), $r->v); unset($r);
try { f(new Inner); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
class Fluent { function set(): static { return $this; } function me(): self { return $this; } static function make(): static { return new static; } }
class Fluent2 extends Fluent {}
echo get_class(Fluent2::make()->set()->me()), "\n";
class BadRet { function r(): static { return new Fluent; } }
try { (new BadRet)->r(); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
$cls = 'Box'; $obj = new Inner;
var_dump($a instanceof $cls, $obj instanceof $cls, $a instanceof $obj, $obj instanceof $obj, 5 instanceof Box);
echo "end\n";
