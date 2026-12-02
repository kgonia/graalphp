<?php
// A fiber suspended inside a builtin's callback keeps that builtin's argument frame with it: the calls the main
// stack makes meanwhile release their own arguments at conversion, and the fiber's call ends with its own.
class A { public $s; function __construct($s = "A2") { $this->s = $s; }
          function __toString(): string { echo "A({$this->s})::toString\n"; return $this->s; }
          function __destruct() { echo "A({$this->s})::destruct\n"; } }
$fiber = new Fiber(function () {
    $r = preg_replace_callback(new A("/x/"), function ($m) { echo "callback suspends\n"; Fiber::suspend(1); echo "callback resumed\n"; return "y"; }, new A("x"));
    echo "fiber call done: $r\n";
    return 5;
});
$fiber->start();
echo "main: suspended\n";
$z = strcmp(new A("m1"), new A("m2"));
echo "main: strcmp done\n";
$z = preg_replace_callback(new A("/q/"), function ($m) { echo "main callback\n"; return "z"; }, new A("q"));
echo "main: second done $z\n";
$fiber->resume();
echo "main: fiber returned ", $fiber->getReturn(), "\n";
echo "end\n";
