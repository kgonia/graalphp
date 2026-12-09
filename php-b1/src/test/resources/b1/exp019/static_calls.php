<?php
class Base {
    public static function create() { return new static(); }
    public static function who() { return static::class; }
    public static function plain($a = '') { return 'plain' . $a; }
    protected static function prot() { return 'prot'; }
    private static function priv() { return 'priv'; }
    public function inst() { return 'inst:' . get_class($this); }
    public static function callPriv() { return Base::priv(); }
    public static function fwd() { return self::who() . ',' . static::who() . ',' . Base::who() . ',' . get_called_class(); }
    public static function __callStatic($n, $a) { return "cs:$n:" . static::class; }
    public function __call($n, $a) { return "c:$n:" . get_class($this); }
}
class Child extends Base {
    public static function callProt() { return Base::prot() . Child::prot(); }
    public function viaThis() { return Base::inst() . '|' . Base::missing() . '|' . Base::priv() . '|' . Child::who(); }
    public static function parentFwd() { return parent::who() . ',' . Base::who(); }
}
abstract class Abs { abstract public static function make(); public static function go() { return static::make(); } }
class Impl extends Abs { public static function make() { return 'made'; } }
trait TS { public static function ts() { return 'ts:' . static::class; } }
class UsesTS { use TS; }

for ($i = 0; $i < 3; $i++) {
    echo Base::plain(), Child::plain('!'), get_class(Child::create()), get_class(Base::create()), Child::who(), Base::who(), "\n";
    echo Child::fwd(), ' ', Base::fwd(), ' ', Child::parentFwd(), "\n";
    echo Base::callPriv(), Child::callProt(), "\n";
    echo Base::prot(), ' ', Base::nothing(), ' ', Child::priv(), "\n";
    echo (new Child)->viaThis(), "\n";
    try { echo Base::inst(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { echo Abs::make(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    echo Impl::go(), UsesTS::ts(), "\n";
    try { echo Nope::f(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
}
class NoMagic { protected static function hidden() { return 'h'; } public static function open() { return NoMagic::hidden(); } }
for ($i = 0; $i < 2; $i++) {
    try { echo NoMagic::hidden(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { echo NoMagic::absent(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    echo NoMagic::open(), "\n";
}
spl_autoload_register(function ($c) { echo "autoload($c)\n"; if ($c === 'LazyS') eval('class LazyS { public static function z() { return "z"; } }'); });
function lz() { return LazyS::z(); }
echo lz(), lz(), "\n";
class Dep {
    #[\Deprecated("use other")]
    public static function old() { return 'old'; }
    public static function call() { return Dep::old(); }
}
for ($i = 0; $i < 2; $i++) echo Dep::old(), Dep::call(), "\n";
