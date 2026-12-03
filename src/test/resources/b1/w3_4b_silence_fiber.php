<?php
// each fiber has its own @ operators and error_reporting (zend_fiber_vm_state); a fiber starts from the INI level
function inner() {
    echo "in fiber: ", error_reporting(), "\n";
    $x = Fiber::suspend('s1');
    echo "resumed in fiber: ", error_reporting(), "\n";
    echo $undefinedInFiber;
    return 'r';
}
$f = new Fiber(function () { $r = @inner(); echo "after @: ", error_reporting(), "\n"; echo $warnsAgain; });
$v = $f->start();
echo "main: ", error_reporting(), " ($v)\n";
echo $undefinedInMain;
$f->resume('go');
echo "end: ", error_reporting(), "\n";
$g = new Fiber(function () { try { @(function () { Fiber::suspend(1); throw new Exception('x'); })(); } catch (Exception $e) { echo "caught: ", error_reporting(), "\n"; } });
$g->start();
echo "main2: ", error_reporting(), "\n";
$g->resume();
echo "main3: ", error_reporting(), "\n";
// a fiber started inside @ starts from the INI level, not the silenced one
$h = new Fiber(function () { echo "fiber starts with ", error_reporting(), "\n"; Fiber::suspend(); echo $loud; });
@$h->start();
echo "main after @start: ", error_reporting(), "\n";
$h->resume();
// error_reporting() inside a fiber sets the INI level too: a later fiber starts from it
$k = new Fiber(function () { error_reporting(E_ALL & ~E_WARNING); Fiber::suspend(); echo "k: ", error_reporting(), "\n"; });
$k->start();
echo "main keeps its own: ", error_reporting(), "\n";
(new Fiber(function () { echo "new fiber: ", error_reporting(), "\n"; }))->start();
$k->resume();
