<?php
function double(int $x): int { return $x * 2; }
function addN(int $n): Closure { return fn(int $x): int => $x + $n; }
class Str { public function __invoke(string $s): string { return strrev($s); } public static function up(string $s): string { return strtoupper($s); } public function wrap(string $s): string { return "[$s]"; } }
echo 5 |> double(...), "\n";
echo 5 |> double(...) |> double(...) |> addN(1), "\n";
echo "abc" |> strrev(...) |> strtoupper(...), "\n";
echo "hello" |> new Str, "\n";
echo "hello" |> Str::up(...), "\n";
echo "hello" |> (new Str)->wrap(...), "\n";
echo "a" . "b" |> strtoupper(...), "\n";
echo 1 + 2 |> double(...), "\n";
var_dump(true && 3 |> double(...));
echo 3 |> (fn($x) => $x ** 2) |> addN(10), "\n";
echo [3, 1, 2] |> (function (array $a): array { sort($a); return $a; }) |> implode(...), "\n";
$f = fn(string $s) => "<$s>";
echo "x" |> $f |> $f, "\n";
echo "  padded  " |> trim(...) |> strlen(...), "\n";
function order(string $t) { echo "eval $t\n"; return $t; }
function mk() { echo "callable\n"; return fn($v) => "got $v"; }
echo order("operand") |> mk(), "\n";
try { 1 |> "no_such_function"; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { 1 |> 5; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
function &get_ref($_) { static $a = "original"; $a .= " " . $_; return $a; }
function &viaPipe(): string { return "input" |> get_ref(...); }
$r = &viaPipe(); $r = "changed"; echo get_ref("x"), "\n";
function gen() { yield 1; yield 2; }
echo array_sum(gen() |> iterator_to_array(...)), "\n";
echo (1 |> double(...)) === 2 ? "same\n" : "different\n";
