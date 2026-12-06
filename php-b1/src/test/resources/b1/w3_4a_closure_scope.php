<?php
// A closure made in a static method keeps its creator's called class (static::), and self/parent where no class
// scope is known (file code, closures) are runtime Errors, not compile errors.
class A {
    public static function make() { return function () { return static::class; }; }
    public static function direct() { return static::class; }
    public function bound() { return function () { return [self::class, static::class]; }; }
}
class B extends A {}
$f = B::make();
var_dump($f());
$g = A::make();
var_dump($g());
var_dump(B::direct());
var_dump((new B)->bound()());

try { var_dump(self::class); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { var_dump(parent::class); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { var_dump(static::class); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { self::f(); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { parent::f(); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
$h = function () { return self::X; };
try { $h(); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
echo "done\n";
