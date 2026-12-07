<?php
class A {
    public protected(set) int $x = 1;
    public private(set) string $s = "a";
    protected private(set) ?int $p = null;
    protected(set) int $y = 2;
    static $KIND = 'object';
    static public $other = 3;
    function setAll() { $this->x = 10; $this->s = "b"; $this->p = 5; $this->y = 20; return $this->p; }
}
class B extends A { function bump() { $this->x++; $this->y = 7; try { $this->s = "z"; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; } } }
$a = new A; echo $a->x, $a->s, $a->y, A::$KIND, A::$other, "\n";
echo $a->setAll(), $a->x, $a->s, $a->y, "\n";
try { $a->x = 3; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { $a->y = 3; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { $a->s = "q"; } catch (Error $e) { echo $e->getMessage(), "\n"; }
$b = new B; $b->bump(); echo $b->x, $b->y, "\n";
A::$KIND = 'k'; echo A::$KIND, "\n";
$r = new ReflectionProperty('A', 'x'); var_dump($r->isProtectedSet(), $r->isPrivateSet(), $r->isPublic());
