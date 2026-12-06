<?php
function counter() { static $n = 0; $local = 10; return ++$n + $local; }
echo counter(), counter(), counter(), "\n";
function unsetter() { static $s = 1; $s++; $v = $s; unset($s); $s = 100; return $v; }
echo unsetter(), unsetter(), "\n";
function &refStatic() { static $x = 0; return $x; }
$x = &refStatic(); $x = 41; echo refStatic(), "\n";
function byRef() { static $arr = []; $a = &$arr; $a[] = count($a); return count($arr); }
echo byRef(), byRef(), "\n";
function rec($d) { static $calls = 0; $calls++; if ($d > 0) rec($d - 1); return $calls; }
echo rec(3), " ", rec(0), "\n";
$f = function () { static $c = 0; return ++$c; };
$g = clone $f; echo $f(), $f(), $g(), "\n";
trait Tr { function tick() { static $t = 0; return ++$t; } }
class A { use Tr; } class B { use Tr; }
$a = new A; $b = new B; echo $a->tick(), $a->tick(), $b->tick(), "\n";
class P { function m() { static $m = 0; return ++$m; } } class C extends P {}
echo (new P)->m(), (new C)->m(), (new P)->m(), "\n";
function inFiber() { static $k = 0; $k++; if (Fiber::getCurrent()) Fiber::suspend($k); return ++$k; }
$fiber = new Fiber(function () { return inFiber(); });
echo $fiber->start(), " ", inFiber(), " ";
$fiber->resume(); echo $fiber->getReturn(), " ", inFiber(), "\n";
