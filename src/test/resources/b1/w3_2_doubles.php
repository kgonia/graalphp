<?php
// W3-2: float CVs (B1Analysis.doubleCvs) at their edges. W3ModularEmitterTest checks which CVs each function
// keeps in JVM doubles and that every mode (doubles on and off, JVM locals, frames) prints PHP 8.5.13's output.
function concat_update() { $x = 1.5; $x .= 'x'; return $x; }
function mod_update() { $x = 7.5; $x %= 2; return $x; }
function shift_update() { $x = 3.5; $x <<= 1; return $x; }
function float_update() { $x = 1.5; $x *= 2; $x -= 0.25; return $x; }
function deferred_left() { $a = 1.5; $b = $a + ($a = 4.0); return "$a $b"; }
function deferred_compare() { $a = 1.0; $c = $a < ($a = 0.5); return var_export_bool($c) . " $a"; }
function closure_by_value() { $x = 2.5; $f = function ($y) use ($x) { return $x * $y; }; $x = 10.0; return $f(2.0) . " $x"; }
function closure_by_ref() { $x = 2.5; $f = function () use (&$x) { $x = $x * 2; }; $f(); return $x; }
function maybe_undefined($flag) { if ($flag) { $x = 1.5; } $g = function () use ($x) { return $x; }; return $g(); }
function float_loop() { $s = 0.0; for ($i = 0; $i < 5; $i++) { $s = $s + $i * 0.5; } return $s; }
function increment_float() { $x = 1.5; $x++; return $x; }
function foreach_float() { $s = 0.0; foreach ([1.5, 2.5] as $v) { $s = $s + $v; } return $s; }
function division() { $x = 1.0; $z = 0.0; try { $y = $x / $z; return $y; } catch (DivisionByZeroError $e) { return $e->getMessage() . ' @' . $e->getLine(); } }
function nan_compare() { $n = sqrt(-1.0) * 1.0; $one = 1.0; return var_export_bool($n < $one) . var_export_bool($n >= $one) . var_export_bool($n != $n); }
function mixed_operand() { $x = 0.5; $y = $x + '1.5'; $z = $y * true; return "$y $z"; }
function var_export_bool($b) { return $b ? 'T' : 'F'; }

echo concat_update(), "\n", mod_update(), "\n", shift_update(), "\n", float_update(), "\n";
echo deferred_left(), "\n", deferred_compare(), "\n";
echo closure_by_value(), "\n", closure_by_ref(), "\n";
var_dump(maybe_undefined(true), maybe_undefined(false));
echo float_loop(), "\n", increment_float(), "\n", foreach_float(), "\n";
echo division(), "\n", nan_compare(), "\n", mixed_operand(), "\n";
