<?php
// PHP 8.3 dynamic class constant fetch: Foo::{expr} and $obj::{expr}, in code and in constant expressions.

class Foo {
    public const BAR = 'bar';
    public const BAZ = self::{'BA' . 'R'} . '!';
    private const SECRET = 's';
    public static function secret(string $n) { return static::{$n}; }
}
class Sub extends Foo {}

function name(string $n) { echo "name($n)\n"; return $n; }
function cls() { echo "cls()\n"; return 'Foo'; }

$n = 'BAR';
var_dump(Foo::{$n}, Foo::{'BAZ'}, Foo::{strtolower('CLASS')});
$foo = new Sub();
$c = 'class';
var_dump($foo::{$n}, $foo::{$c});
var_dump(cls()::{name('BAR')});
var_dump(Foo::secret('SECRET'));

foreach ([null, 42, 1.5, true, [], new stdClass()] as $bad) {
    try { Foo::{$bad}; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
}
try { Foo::{'NOPE'}; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { Foo::{'SECRET'}; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { 'Missing'::{'X'}; } catch (Error $e) { echo $e->getMessage(), "\n"; }

$closure = function () { return [self::{'BAR'}, static::{'BAZ'}]; };
var_dump(Closure::bind($closure, null, Sub::class)());
