<?php
class D {
    public $n;
    public function __construct($n) { $this->n = $n; }
    public function __destruct() { echo "dtor {$this->n}\n"; }
}
class T {
    public function __destruct() { echo "T dtor\n"; throw new Exception("from dtor"); }
}
$a = new D("a");
function f($x) { throw new Exception("main"); }
f(new T);
