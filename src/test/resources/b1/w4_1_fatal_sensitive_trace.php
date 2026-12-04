<?php
function f($a, #[\SensitiveParameter] ...$rest) { throw new Exception("x"); }
function g(#[\SensitiveParameter] $a) { throw new Exception("y"); }
class K { function m(#[\SensitiveParameter] $p, $q = 5) { throw new Exception("z"); } static function s(#[SensitiveParameter] $x) { throw new Exception("w"); } }
$c = function (#[\SensitiveParameter] $s) { throw new Exception("c"); };
function t1() { f(1,2,3); } function t2() { g(1, 2, 3); } function t3() { (new K)->m("a"); } function t4() { K::s([1]); }
function t5($c) { $c("pw"); }
foreach (['t1','t2','t3','t4'] as $t) {
  try { $t(); } catch (Exception $e) { echo $e->getTraceAsString(), "\n"; $tr = $e->getTrace(); var_dump($tr[0]['args']); }
}
try { t5($c); } catch (Exception $e) { echo $e->getTraceAsString(), "\n"; }
class D { public function __destruct() { echo "D destroyed\n"; } }
function h(#[\SensitiveParameter] $v) { return new Exception("h"); }
$x = h(new D);
echo "before unset\n";
$v = $x->getTrace()[0]['args'][0];
var_dump($v);
var_dump($v->getValue());
unset($x);
echo "after unset x\n";
unset($v);
echo "after unset v\n";
$s = new SensitiveParameterValue(42);
var_dump($s->getValue());
var_dump($s);
print_r($s); echo "\n";
echo json_encode($s), "\n";
echo get_class($s), "\n";
try { new SensitiveParameterValue(); } catch (ArgumentCountError $e) { echo $e->getMessage(), "\n"; }
function u(#[\SensitiveParameter] $secret) { throw new RuntimeException("boom"); }
u("hunter2");
