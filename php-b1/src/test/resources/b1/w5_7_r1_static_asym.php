<?php
// W5-7 R1: asymmetric visibility of static properties (P1-4): "modify" for =, list() and ??=, "indirectly modify" for
// every other write fetch, the mangled (empty) name of a non-public one, objects written through
class R3 {
    public private(set) static int $x = 1;
    public protected(set) static array $a = [];
    protected private(set) static int $p = 5;
    public private(set) static ?R3 $o = null;
    static function bump() { self::$x++; self::$a[] = 'in'; static::$p += 1; return self::$x; }
    static function &ref() { return self::$x; }
}
class S3 extends R3 {
    static function sub() {
        try { self::$a[] = 'sub'; echo "sub a ok ", count(self::$a), "\n"; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
        try { parent::$x = 9; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
        try { static::$p = 9; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
        echo static::$p, "\n";
    }
}
function by(&$v) { $v = 7; }
$tests = [
    'assign' => function () { R3::$x = 2; },
    'inc' => function () { R3::$x++; },
    'preinc' => function () { --R3::$x; },
    'op' => function () { R3::$x += 3; },
    'coalesce' => function () { R3::$o ??= new R3; },
    'dim' => function () { R3::$a[] = 1; },
    'dimkey' => function () { R3::$a['k'] = 1; },
    'ref' => function () { $r = &R3::$x; $r = 5; },
    'byref' => function () { by(R3::$x); },
    'foreachref' => function () { foreach (R3::$a as &$v) {} },
    'list' => function () { [R3::$x] = [4]; },
    'read' => function () { echo "read ", R3::$x, " ", count(R3::$a), "\n"; },
    'isset' => function () { echo "isset ", var_export(isset(R3::$x), true), "\n"; },
    'bump' => function () { echo "bump ", R3::bump(), "\n"; },
    'sub' => function () { S3::sub(); },
    'protread' => function () { echo R3::$p; },
];
foreach ($tests as $name => $t) {
    try { $t(); echo "$name ok\n"; } catch (Error $e) { echo "$name ", get_class($e), ": ", $e->getMessage(), "\n"; }
}
echo R3::$x, " ", json_encode(R3::$a), "\n";
$cl = Closure::bind(function () { R3::$x = 100; return R3::$x; }, null, R3::class);
echo $cl(), "\n";
$rp = new ReflectionProperty(R3::class, 'x'); $rp->setValue(null, 50); echo R3::$x, "\n";

// a static that holds an object: only the object is written; references, dims and by-reference sends are not
class Box { public $p = 0; }
class R4 {
    public private(set) static ?Box $o = null;
    public private(set) static array $l = [[1]];
    public private(set) static int $x = 1;
    protected private(set) static int $q = 1;
    static function init() { self::$o = new Box; }
}
class S4 extends R4 {
    static function t() {
        try { static::$q++; } catch (Error $e) { echo $e->getMessage(), "\n"; }
        try { $r = &static::$q; } catch (Error $e) { echo $e->getMessage(), "\n"; }
        try { S4::$x = 5; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    }
}
R4::init();
$y = 5;
$tests = [
    'objprop' => function () { R4::$o->p = 7; echo R4::$o->p, "\n"; },
    'objpropinc' => function () { R4::$o->p++; echo R4::$o->p, "\n"; },
    'bindref' => function () { global $y; R4::$x = &$y; },
    'nested' => function () { R4::$l[0][] = 2; },
    'readnested' => function () { echo R4::$l[0][0], "\n"; },
    'unsetdim' => function () { unset(R4::$l[0]); },
    'issetdim' => function () { var_dump(isset(R4::$l[0][0])); },
    'dyn' => function () { $c = 'R4'; $c::$x = 3; },
    'dynname' => function () { $n = 'x'; R4::$$n = 3; },
    'dyninc' => function () { $c = 'R4'; $c::$x++; },
    'inherited' => function () { S4::$x = 3; },
    'next' => function () { next(R4::$l); },
    'sort' => function () { sort(R4::$l); },
    'callref' => function () { $f = 'sort'; $f(R4::$l); },
    'foreachval' => function () { foreach (R4::$l as $v) {} },
    'sub' => function () { S4::t(); },
];
foreach ($tests as $name => $t) {
    try { $t(); echo "$name ok\n"; } catch (Error $e) { echo "$name ", get_class($e), ": ", $e->getMessage(), "\n"; }
}
echo R4::$x, json_encode(R4::$l), "\n";
