<?php
function id($l) { echo "@$l:", spl_object_id(new stdClass), "\n"; }
class Bag implements IteratorAggregate {
    private $items = ['a' => 1, 'b' => 2];
    public function getIterator(): Iterator { yield from $this->items; }
}
$b = new Bag;
id('a');
foreach ($b as $k => $v) { echo "$k=$v "; }
id('b');
class Range implements Iterator {
    private $i;
    public function __construct(private int $from, private int $to) { $this->i = $from; }
    public function current(): mixed { return $this->i * 10; }
    public function key(): mixed { return "k" . $this->i; }
    public function next(): void { $this->i++; }
    public function rewind(): void { $this->i = $this->from; }
    public function valid(): bool { return $this->i <= $this->to; }
}
foreach (new Range(1, 3) as $k => $v) echo " $k:$v";
id('c');
foreach (new Range(1, 2) as $v) { echo " $v"; break; }
id('d');
class Nested implements IteratorAggregate {
    public function getIterator(): Traversable { return new Bag2; }
}
class Bag2 implements IteratorAggregate {
    public function getIterator(): Generator { yield 'x' => 1; yield 'y' => 2; }
}
foreach (new Nested as $k => $v) echo "$k$v ";
id('e');
$x = new stdClass; $y = new stdClass; $z = new stdClass;
id('f');
foreach (new Nested as $k => $v) echo "$k$v ";
id('g');
