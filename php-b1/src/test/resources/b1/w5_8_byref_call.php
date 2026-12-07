<?php
function &get() { static $a = [1, 2, 3]; return $a; }
function &getObj() { static $o = null; $o ??= new ArrayObject([1]); return $o; }
function inc(&$x) { $x++; }
get()[0] = 7;
var_dump(get());
inc(get()[1]);
var_dump(get()[1]);
get()[] = 4;
echo count(get()), "\n";
$r = &get()[2];
$r = "ref";
var_dump(get()[2]);
function plain() { return [1, 2]; }
var_dump(plain()[0]);
try { inc(plain()[0]); } catch (Error $e) { echo $e->getMessage(), "\n"; }
function &chain() { static $c = ['x' => ['y' => 1]]; return $c; }
chain()['x']['y'] = 5;
echo chain()['x']['y'], "\n";
function f() { static $n = 0; return ++$n; }
$g = f(...); $g(); echo f(), $g(), "\n";
