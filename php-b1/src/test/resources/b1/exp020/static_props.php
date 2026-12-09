<?php
// exp020 Part 1: static property sites (Foo::$p, fixed self::$p / parent::$p) read, written, assigned, rebound.
class Base {
    public static $pub = 'pub';
    protected static $prot = 'prot';
    private static $priv = 'priv';
    public static array $list = [];
    public static int $count = 0;
    public static $obj;
    public static function readAll() { return self::$pub . self::$prot . self::$priv . static::$pub . Base::$pub; }
    public static function bump() { self::$count++; self::$list[] = self::$count; Base::$count += 10; return self::$count; }
    public static function setPriv($v) { self::$priv = $v; return self::$priv; }
    public function inst() { return self::$prot . '/' . static::$prot . '/' . self::$priv; }
}
class Child extends Base {
    public static $pub = 'child-pub';
    public static function readParent() { return parent::$pub . ',' . parent::$prot . ',' . self::$pub . ',' . static::$pub . ',' . self::$prot; }
    public static function readParentPriv() { return parent::$priv; }
    public static function bumpParent() { parent::$count++; return parent::$count . '/' . self::$count; }
}
class GrandChild extends Child {}

for ($i = 0; $i < 3; $i++) {
    echo Base::readAll(), ' ', Child::readAll(), ' ', Child::readParent(), ' ', GrandChild::readParent(), "\n";
    echo Base::bump(), ' ', Child::bump(), ' ', Child::bumpParent(), ' ', json_encode(Base::$list), ' ', Base::$count, ' ', Child::$count, "\n";
    echo (new Child)->inst(), ' ', Base::$pub, Child::$pub, GrandChild::$pub, "\n";
    try { echo Base::$prot; } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { echo Child::$priv; } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { echo Child::readParentPriv(); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { echo Base::$nope; } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { Base::$nope = 1; } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { Base::$count = 'abc'; } catch (TypeError $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    Base::$count = '7';
    var_dump(Base::$count);
}

// =& rebinding: a site that resolved the old slot must see the new reference, reading and writing
class Ref {
    public static $x = 'orig';
    public static function get() { return self::$x; }
    public static function set($v) { self::$x = $v; }
    public static function append($v) { self::$x .= $v; }
}
$a = 'A';
for ($i = 0; $i < 2; $i++) { echo Ref::get(), Ref::$x, ' '; Ref::set("s$i"); Ref::append('+'); echo Ref::$x, "\n"; }
Ref::$x = &$a;
echo Ref::get(), Ref::$x, "\n";
Ref::set('viaSet');
echo $a, ' ', Ref::get(), "\n";
$a = 'changedA';
echo Ref::get(), ' ', Ref::$x, "\n";
Ref::append('!');
echo $a, "\n";
$b = ['bee'];
Ref::$x = &$b;
Ref::$x[] = 'sting';
echo json_encode($b), ' ', json_encode(Ref::get()), ' ', $a, "\n";
$r = &Ref::$x;
$r = 'through-ref';
echo Ref::get(), ' ', json_encode($b), "\n";
unset($r);
function rebindIn() { $local = 'local'; Ref::$x = &$local; Ref::set('local-set'); return $local; }
echo rebindIn(), ' ', Ref::get(), "\n";

// asymmetric visibility (PHP 8.5 static properties)
class Asym {
    public private(set) static string $ps = 'ps';
    public protected(set) static string $prs = 'prs';
    public private(set) static ?ArrayObject $obj = null;
    public private(set) static array $arr = [];
    public static function init() { self::$obj = new ArrayObject([]); self::$ps = 'ps-set'; self::$arr[] = 'self'; }
}
class AsymChild extends Asym {
    public static function setProt($v) { self::$prs = $v; parent::$prs .= '!'; return self::$prs; }
    public static function setPriv($v) { parent::$ps = $v; }
}
Asym::init();
for ($i = 0; $i < 2; $i++) {
    echo Asym::$ps, ' ', Asym::$prs, ' ', AsymChild::setProt("p$i"), "\n";
    try { Asym::$ps = 'x'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { Asym::$prs = 'x'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { AsymChild::setPriv('x'); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { Asym::$arr[] = 'outside'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { Asym::$ps .= 'x'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    Asym::$obj[] = "item$i"; // the object is modified, not the property
    echo count(Asym::$obj), ' ', json_encode(Asym::$arr), "\n";
}

// trait static properties: each class using the trait has its own
trait Counter {
    public static $n = 0;
    private static $secret = 's';
    public static function inc() { return ++self::$n . self::$secret . static::$n; }
}
class UseA { use Counter; }
class UseB { use Counter; }
for ($i = 0; $i < 2; $i++) echo UseA::inc(), ' ', UseB::inc(), ' ', UseA::inc(), ' ', UseA::$n, UseB::$n, "\n";

// closures are no fixed scope: static:: follows the called class, a protected static is read from the class's scope
class CA { public static $v = 'CA'; protected static $hid = 'hidA';
    public static function mk() { return function () { return CA::$v . ':' . static::$v . ':' . self::$hid . ':' . CA::$hid; }; }
    public static function mkStatic() { return static function () { return static::$v; }; } }
class CC extends CA { public static $v = 'CC'; }
$f = CA::mk();
for ($i = 0; $i < 2; $i++) {
    echo $f(), ' ', Closure::bind($f, null, CC::class)(), ' ', CC::mkStatic()(), ' ', CA::mkStatic()(), ' ', $f(), "\n";
    $g = function () { return CA::$hid; };
    try { echo $g(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    echo Closure::bind($g, null, CA::class)(), Closure::bind($g, null, CC::class)(), "\n";
    try { echo $g(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
}

// lazily evaluated defaults: the first access evaluates them (and retries after a failure)
class Lazy { public static $v = LAZY_C . '-v'; public static function get() { return self::$v; } }
for ($i = 0; $i < 2; $i++) { try { echo Lazy::get(), "\n"; } catch (Error $e) { echo $e->getMessage(), "\n"; } }
define('LAZY_C', 'lazy');
echo Lazy::get(), Lazy::$v, "\n";

// array and object values, and a destructor reading statics at shutdown
class Holder {
    public static $arr = ['a' => ['b' => 1]];
    public static $self;
    public static $cycle;
    public $name;
    public function __construct($n) { $this->name = $n; }
    public function __destruct() { echo "destruct {$this->name} ", json_encode(Holder::$arr), ' ', Ref::get() === null ? 'null' : 'set', "\n"; }
}
Holder::$self = new Holder('static');
Holder::$arr['a']['c'] = 2;
Holder::$cycle = new ArrayObject();
Holder::$cycle['me'] = Holder::$cycle;
$h = new Holder('global');
echo json_encode(Holder::$arr), "\n";
