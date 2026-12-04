<?php
class A {
    private readonly int $p;
    function read() { return $this->p; }
}
class B extends A {
    public int $p = 4;
}
try { (new B)->read(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
