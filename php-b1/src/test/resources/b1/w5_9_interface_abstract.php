<?php
// Interface and abstract properties, asymmetric visibility and hooks on promoted constructor parameters.

interface HasName {
    public string $name { get; }
}
interface HasCounter {
    public int $counter { get; set; }
}

class Person implements HasName, HasCounter {
    public int $counter = 0;
    public function __construct(public readonly string $name) {}
}

abstract class Shape {
    abstract public float $area { get; }
    public function describe(): string { return static::class . ' ' . round($this->area, 2); }
}
final class Square extends Shape {
    public function __construct(private float $side) {}
    public float $area { get => $this->side ** 2; }
}
final class Circle extends Shape {
    public float $area;
    public function __construct(float $r) { $this->area = M_PI * $r * $r; }
}

$p = new Person('Ada');
$p->counter++;
var_dump($p instanceof HasName, $p->name, $p->counter);
echo (new Square(3))->describe(), "\n";
echo (new Circle(1))->describe(), "\n";

$r = new ReflectionProperty(Shape::class, 'area');
var_dump($r->isAbstract(), $r->isVirtual());
$r = new ReflectionProperty(HasCounter::class, 'counter');
var_dump($r->isAbstract());

// asymmetric visibility and hooks on promoted parameters
class Account {
    public function __construct(
        public private(set) int $balance = 0,
        protected(set) string $owner = 'nobody',
        public string $currency = 'EUR' { set => strtoupper($value); },
    ) {}
    public function deposit(int $amount): void { $this->balance += $amount; }
}
class Joint extends Account {
    public function rename(string $owner): void { $this->owner = $owner; }
}

$a = new Joint(10, 'ann', 'usd');
$a->deposit(5);
$a->rename('bob');
var_dump($a->balance, $a->owner, $a->currency);
try { $a->balance = 0; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { $a->owner = 'eve'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
$rp = new ReflectionProperty(Account::class, 'balance');
var_dump($rp->isPrivateSet(), $rp->isPromoted());
