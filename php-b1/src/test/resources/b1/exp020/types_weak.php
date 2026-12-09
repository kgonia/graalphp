<?php
// exp020 Parts 3 and 4: parameter types accepted in weak mode (B1Types.accept, B1Frame.checkFast)
interface I1 {}
interface I2 {}
class A implements I1, I2 { public function __toString(): string { return 'A!'; } }
class B extends A {}
class C implements I1 {}
class Str { public function __toString(): string { return '42'; } }
class Inv { public function __invoke() { return 'inv'; } }
class InvStr { public function __invoke() { return 'inv'; } public function __toString(): string { return 'invstr'; } }
class_alias('A', 'AliasA');
spl_autoload_register(function ($c) { echo "autoload($c)\n"; });

function show($v) { return is_object($v) ? get_class($v) : (is_array($v) ? 'array' : var_export($v, true)); }
function probe(callable $f, array $values) {
    $out = [];
    foreach ($values as $v) {
        try { $out[] = show($f($v)); } catch (TypeError $e) { $out[] = 'TE'; }
    }
    return implode(',', $out);
}
function tInt(int $x) { return $x; }
function tFloat(float $x) { return $x; }
function tString(string $x) { return $x; }
function tBool(bool $x) { return $x; }
function tNullInt(?int $x) { return $x; }
function tIntString(int|string $x) { return $x; }
function tFloatString(float|string $x) { return $x; }
function tIntFloat(int|float $x) { return $x; }
function tIntBool(int|bool $x) { return $x; }
function tFloatBool(float|bool $x) { return $x; }
function tStringBool(string|bool $x) { return $x; }
function tTrue(true $x) { return $x; }
function tFalse(false|int $x) { return $x; }
function tIntArray(int|array $x) { return $x; }
function tCallableInt(callable|int $x) { return $x; }
function tCallableString(callable|string $x) { return $x; }
function tCallable(callable $x) { return $x; }
function tCallableBool(callable|bool $x) { return $x; }
function tCallableFloat(callable|float $x) { return $x; }
function tIterable(iterable $x) { return $x; }
function tIterableInt(iterable|int $x) { return $x; }
function tObject(object $x) { return $x; }
function tObjectInt(object|int $x) { return $x; }
function tMixed(mixed $x) { return $x; }
function tClass(A $x) { return $x; }
function tAlias(AliasA $x) { return $x; }
function tClassInt(A|int $x) { return $x; }
function tClassString(A|string $x) { return $x; }
function tClassFloat(C|float $x) { return $x; }
function tInter(I1&I2 $x) { return $x; }
function tDnf((I1&I2)|C|null $x) { return $x; }
function tDnfInt((I1&I2)|int $x) { return $x; }
function tUnknown(Missing|int $x) { return $x; }
function tStringable(Stringable|int $x) { return $x; }
function tClosure(Closure $x) { return $x; }
function tVariadic(int ...$xs) { return array_sum($xs); }
function tDefault(int $a, string $b = 'd', ?A $c = null) { return $a . $b . show($c); }
function tByRef(int &$x) { $x++; return $x; }

$fp = fopen('php://memory', 'r');
$values = [0, 1, 42, -7, 1.0, 1.5, 1e20, INF, '7', '7.0', '7.5', ' 7', '7 ', 'abc', '', '1e3', true, false, null, [], [1], new A, new B, new C, new Str, new Inv, 'strlen', 'A::nope', 'Str::x', [new Inv, '__invoke'], function () {}, $fp, new InvStr, 'Nowhere::m', 'Str::__toString'];
$fns = ['tInt', 'tFloat', 'tString', 'tBool', 'tNullInt', 'tIntString', 'tFloatString', 'tIntFloat', 'tIntBool', 'tFloatBool',
    'tStringBool', 'tTrue', 'tFalse', 'tIntArray', 'tCallableInt', 'tCallableString', 'tCallable', 'tCallableBool', 'tCallableFloat', 'tIterable', 'tIterableInt',
    'tObject', 'tObjectInt', 'tMixed', 'tClass', 'tAlias', 'tClassInt', 'tClassString', 'tClassFloat', 'tInter', 'tDnf', 'tDnfInt',
    'tUnknown', 'tStringable', 'tClosure'];
for ($round = 0; $round < 2; $round++) {
    foreach ($fns as $fn) echo str_pad($fn, 16, "."), probe($fn, $values), "\n";
}
for ($round = 0; $round < 2; $round++) {
    echo tVariadic(), tVariadic(1, '2', 3.0, true), ' ', tDefault(1), tDefault('2', 3), tDefault(3, 'x', new B), "\n";
    $n = '5'; echo tByRef($n), ' ', var_export($n, true), "\n";
    foreach ([fn() => tVariadic(1, 'x'), fn() => tDefault(), fn() => tDefault(1, [], null), fn() => tDefault(1, 'b', new C), fn() => tInt(),
             fn() => tClass(new C), fn() => tInter(new C), fn() => tCallable('nope'), fn() => tIntString(null), fn() => tUnknown(new C)] as $f) {
        try { $f(); } catch (Error $e) { echo get_class($e), ': ', preg_replace('/called in .* on line \d+/', 'called in X', $e->getMessage()), "\n"; }
    }
}

// a value's __toString throws while its argument is checked: the argument stays owned until it is released
class Boom {
    public $n;
    public function __construct($n) { $this->n = $n; echo "make $n\n"; }
    public function __toString(): string { throw new RuntimeException("boom {$this->n}"); }
    public function __destruct() { echo "destruct {$this->n}\n"; }
}
class Tick { public $n; public function __construct($n) { $this->n = $n; } public function __destruct() { echo "tick {$this->n}\n"; } }
function wantsString(string $s, Tick $t) { return $s; }
function wantsStringFirst(Tick $t, string $s) { return $s; }
for ($i = 0; $i < 2; $i++) {
    try { echo wantsString(new Boom("a$i"), new Tick("a$i")), "\n"; } catch (RuntimeException $e) { echo 'caught ', $e->getMessage(), "\n"; }
    try { echo wantsStringFirst(new Tick("b$i"), new Boom("b$i")), "\n"; } catch (RuntimeException $e) { echo 'caught ', $e->getMessage(), "\n"; }
    try { $keep = new Boom("c$i"); echo wantsString($keep, new Tick("c$i")), "\n"; } catch (RuntimeException $e) { echo 'caught ', $e->getMessage(), "\n"; }
    unset($keep);
    echo "after $i\n";
}

// self, parent and static types in methods
class P0 {}
class P1 extends P0 {
    public function s(self $x): self { return $x; }
    public function p(parent $x): parent { return $x; }
    public function st(): static { return $this; }
    public static function wrongStatic(): static { return new P0; }
    public function nullable(?self $x = null) { return $x === null ? 'null' : get_class($x); }
}
class P2 extends P1 {}
for ($i = 0; $i < 2; $i++) {
    $p = new P2;
    echo get_class($p->s(new P2)), get_class($p->s(new P1)), get_class($p->p(new P1)), get_class($p->p(new P0)), get_class($p->st()), $p->nullable(), $p->nullable(new P2), "\n";
    foreach ([fn() => $p->s(new P0), fn() => $p->p(new C), fn() => P1::wrongStatic(), fn() => $p->nullable(new C)] as $f) {
        try { $f(); } catch (TypeError $e) { echo preg_replace('/called in .* on line \d+/', 'called in X', $e->getMessage()), "\n"; }
    }
}
