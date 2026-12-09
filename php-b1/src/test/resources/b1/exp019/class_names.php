<?php
namespace App;

class Foo { public static function c() { return get_called_class(); } }
class Bar extends Foo {
    public function names() { return [self::class, static::class, parent::class, $this::class, get_class($this), get_parent_class($this)]; }
    public static function sn() { return [self::class, static::class, parent::class, get_called_class()]; }
}
class Baz extends Bar {}
trait TT { public function who() { return self::class . '|' . static::class . '|' . __CLASS__; } }
class UsesTT { use TT; }

\spl_autoload_register(function ($c) { echo "autoload($c)\n"; });
echo Foo::class, '|', NoSuch::class, '|', \Other\Thing::class, '|', foo::class, '|', Missing::class, "\n";
for ($i = 0; $i < 2; $i++) {
    echo \json_encode((new Baz)->names()), "\n";
    echo \json_encode(Baz::sn()), \json_encode(Bar::sn()), "\n";
    echo Baz::c(), Foo::c(), "\n";
}
$o = new Baz;
echo $o::class, \get_class($o), \get_parent_class($o), "\n";
$x = Foo::class; $x .= 'X'; $y = $o::class; $y[0] = 'Z'; $z = \get_class($o); $z .= '!';
echo Foo::class, ' ', $x, ' ', $o::class, ' ', $y, ' ', \get_class($o), ' ', $z, "\n";
$anon = new class extends Foo {};
echo $anon::class === \get_class($anon) ? 'same' : 'diff', \str_contains($anon::class, "@anonymous") ? '|anon' : '|named', "\n";
echo \strlen($anon::class) === \strlen(\get_class($anon)) ? 'len' : 'nolen', "\n";
echo (new UsesTT)->who(), "\n";
$f = function () { return static::class . '/' . self::class; };
$g = \Closure::bind($f, null, Foo::class);
$h = \Closure::bind($f, null, Baz::class);
echo $g(), ' ', $h(), "\n";
try { echo (function () { return self::class; })(); } catch (\Error $e) { echo $e->getMessage(), "\n"; }
$s = 'str';
try { echo $s::class; } catch (\TypeError $e) { echo $e->getMessage(), "\n"; }
echo \get_parent_class(new Foo) === false ? 'nop' : 'p', "\n";
