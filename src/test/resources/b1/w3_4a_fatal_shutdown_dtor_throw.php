<?php
class D {
    public $n;
    public function __construct($n) { $this->n = $n; }
    public function __destruct() { echo "dtor {$this->n}\n"; }
}
class T {
    public function __destruct() { echo "T dtor\n"; throw new Exception("boom"); }
}
$a = new D("a");
$t = new T;
$b = new D("b");
