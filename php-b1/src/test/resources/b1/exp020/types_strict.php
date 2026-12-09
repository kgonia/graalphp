<?php
declare(strict_types=1);
// exp020 Part 3: parameter types accepted in strict mode, and internal callers (strict_types does not reach them)
interface I1 {}
class A implements I1 { public function __toString(): string { return 'A!'; } }
class InvStr { public function __invoke() { return 'inv'; } public function __toString(): string { return 'invstr'; } }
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
function tFloatString(float|string $x) { return $x; }
function tIntString(int|string $x) { return $x; }
function tFloatBool(float|bool $x) { return $x; }
function tNullFloat(?float $x) { return $x; }
function tCallableString(callable|string $x) { return $x; }
function tCallableBool(callable|bool $x) { return $x; }
function tCallableFloat(callable|float $x) { return $x; }
function tClassFloat(A|float $x) { return $x; }
function tIterable(iterable $x) { return $x; }
function tFalseString(false|string $x) { return $x; }
function tStringable(Stringable|string $x) { return $x; }

$values = [0, 7, 1.0, 1.5, '7', '7.5', 'abc', true, false, null, [], new A, new InvStr, 'strlen', 'Nowhere::m', function () {}];
$fns = ['tInt', 'tFloat', 'tString', 'tBool', 'tFloatString', 'tIntString', 'tFloatBool', 'tNullFloat', 'tCallableString',
    'tCallableBool', 'tCallableFloat', 'tClassFloat', 'tIterable', 'tFalseString', 'tStringable'];
for ($round = 0; $round < 2; $round++) {
    foreach ($fns as $fn) echo str_pad($fn, 16, "."), probe($fn, $values), "\n";
    // an internal function calls back in weak mode: array_map's callback arguments coerce
    echo json_encode(array_map('tInt', ['5', 6.0, true])), ' ', json_encode(array_map('tFloatString', [5, '6', 7.5])), "\n";
    try { echo json_encode(array_map('tInt', ['x'])); } catch (TypeError $e) { echo preg_replace('/called in .* on line \d+/', 'called in X', $e->getMessage()), "\n"; }
    try { tFloat('1.5'); } catch (TypeError $e) { echo preg_replace('/called in .* on line \d+/', 'called in X', $e->getMessage()), "\n"; }
    try { tFloatString(null); } catch (TypeError $e) { echo preg_replace('/called in .* on line \d+/', 'called in X', $e->getMessage()), "\n"; }
}
