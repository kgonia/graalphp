<?php
// P1-1: uncaught exception releases exception first, then runs normal shutdown destructors
class D {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __destruct() { echo "dtor {$this->n}\n"; }
}
function f($d) { throw new Exception("x"); }
$live = new D('global');
f(new D('in-trace'));
