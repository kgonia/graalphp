<?php
// P0-1: parent private method shadowed by child/grandchild/trait public method
class A {
    private function f() { echo "A::f\n"; }
    public function g() { $this->f(); }
}
class B extends A {
    public function f() { echo "B::f\n"; }
}
class C extends B {}
class D extends B {
    public function f() { echo "D::f\n"; }
}
trait T {
    public function f() { echo "T::f\n"; }
}
class E extends A {
    use T;
}

$b = new B; $b->g(); $b->f();
$c = new C; $c->g(); $c->f();
$d = new D; $d->g(); $d->f();
$e = new E; $e->g(); $e->f();
