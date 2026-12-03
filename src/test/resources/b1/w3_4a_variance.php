<?php
// P0-2: covariant return types and contravariant parameter types
class P {
    function a(): self { return $this; }
    function b(): P { return $this; }
    function c(): P { return $this; }
    function d(): P { return $this; }
    function e(): object { return $this; }
    function f(): iterable { return []; }
    function g(): iterable { return []; }
    function h(): ?P { return null; }
    function i(): ?P { return null; }
    function j(): int|string { return 1; }
    function k(): bool { return false; }
    function l(): callable { return function () {}; }
    function m(): Countable { return new MyCount; }
    function n(): Traversable { return new MyIter; }
    function o(): void {}
    function p(): static { return $this; }
    function q(Q $x) {}
    function r(array $x) {}
    function s(int $x) {}
    function t(P $x) {}
    function u($x) {}
    function v(int $x) {}
}
class MyCount implements Countable {
    public function count(): int { return 1; }
}
class MyIter implements Iterator {
    public function current(): mixed { return 1; }
    public function key(): mixed { return 0; }
    public function next(): void {}
    public function rewind(): void {}
    public function valid(): bool { return false; }
}
class MyAgg implements IteratorAggregate {
    public function getIterator(): Generator { yield 1; }
}
class Q extends P {
    function a(): static { return $this; }
    function b(): Q { return $this; }
    function c(): self { return $this; }
    function d(): static { return $this; }
    function e(): Q { return $this; }
    function f(): array { return []; }
    function g(): MyIter { return new MyIter; }
    function h(): Q { return $this; }
    function i(): ?Q { return null; }
    function j(): int { return 1; }
    function k(): false { return false; }
    function l(): Closure { return function () {}; }
    function m(): MyCount { return new MyCount; }
    function n(): Iterator { return new MyIter; }
    function o(): never { throw new Exception("never"); }
    function q(P $x) {}
    function r(iterable $x) {}
    function s(int|string $x) {}
    function t(object $x) {}
    function u(mixed $x) {}
    function v($x) {}
}
final class FinalQ extends P {
    function p(): self { return $this; }
}
abstract class AbsBase {
    abstract function make(): P;
}
trait AbsTrait {
    abstract function build(): P;
}
interface Maker {
    function create(): P;
}
class Concrete extends AbsBase implements Maker {
    use AbsTrait;
    function make(): Q { return new Q; }
    function build(): Q { return new Q; }
    public function create(): Q { return new Q; }
}

$q = new Q;
var_dump($q->b() instanceof Q, $q->k(), $q->m()->count());
$c = new Concrete;
var_dump($c->make() instanceof Q, $c->build() instanceof Q, $c->create() instanceof Q);
$fq = new FinalQ;
var_dump($fq->p() instanceof FinalQ);
foreach (new MyAgg as $v) echo "agg:$v\n";
echo "ok\n";
