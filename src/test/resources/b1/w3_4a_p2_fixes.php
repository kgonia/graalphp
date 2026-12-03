<?php
// P2-2, P2-5, P2-6, P2-7, P2-8, P2-9, P2-11
// P2-2: is_callable('C::anything') with __callStatic
class DynStatic {
    static function __callStatic($n, $a) { return $n; }
    private static function priv() {}
}
var_dump(is_callable('DynStatic::anything'), is_callable(['DynStatic', 'anything']), is_callable('DynStatic::priv'));

// P2-5: defined('Class::CONST') with visibility and autoload
spl_autoload_register(function ($cls) {
    if ($cls === 'LazyConst') {
        eval('class LazyConst { public const OK = 1; private const NO = 2; }');
    }
});
var_dump(defined('LazyConst::OK'), defined('LazyConst::NO'), defined('LazyConst::MISSING'), defined('NoSuchClass::X'), defined('LazyConst::class'));

// P2-6: trait members ordered after class's own and before inherited
class BaseOrd { public $p = 1; function pm() {} }
trait TraitOrd { public $t = 2; function tm() {} }
class ChildOrd extends BaseOrd { use TraitOrd; public $c = 3; function cm() {} }
var_dump(get_class_methods('ChildOrd'), array_keys(get_class_vars('ChildOrd')));

// P2-7: integer-like dynamic property names in foreach yield string keys
$d = new stdClass;
$d->{'0'} = 1;
$d->{123} = 2;
$d->{'a'} = 3;
foreach ($d as $k => $v) var_dump($k);
foreach ($d as $k => &$v) var_dump($k);

// P2-8: current() value released before catch when key() throws
class KeyD {
    public $t;
    function __construct($t) { $this->t = $t; }
    function __destruct() { echo "dtor:{$this->t}\n"; }
}
class BadKeyIt implements Iterator {
    public $i = 0;
    function rewind(): void {}
    function valid(): bool { return $this->i < 2; }
    function current(): mixed { return new KeyD("c{$this->i}"); }
    function key(): mixed {
        if ($this->i === 1) throw new Exception("keyboom");
        return "k{$this->i}";
    }
    function next(): void { $this->i++; }
}
try {
    foreach (new BadKeyIt as $k => $v) echo "body:$k\n";
} catch (Exception $e) {
    echo "caught:", $e->getMessage(), "\n";
}
unset($v);

// P2-9: iterable displays as Traversable|array in type errors
function takesIter(iterable $x) {}
function takesNullIter(?iterable $x) {}
try { takesIter(1); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { takesNullIter(1); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }

// P2-11: isset(Nope::$x) throws Error: Class "Nope" not found
try { var_dump(isset(Nope::$x)); } catch (Error $e) { echo $e->getMessage(), "\n"; }
