<?php
// P1-4: yield from over Iterator and IteratorAggregate (with D17 teardown and throw/close)
class D {
    public $tag;
    function __construct($t) { $this->tag = $t; }
    function __destruct() { echo "dtor:{$this->tag}\n"; }
}
class It implements Iterator {
    public $i = 0;
    public $prefix;
    function __construct($prefix = "k") { $this->prefix = $prefix; }
    function current(): mixed { return new D("{$this->prefix}{$this->i}"); }
    function key(): mixed { return "{$this->prefix}{$this->i}"; }
    function next(): void { $this->i++; }
    function rewind(): void { $this->i = 0; }
    function valid(): bool { return $this->i < 3; }
}
class Agg implements IteratorAggregate {
    function getIterator(): Traversable { return new It("a"); }
}
class AggGen implements IteratorAggregate {
    function getIterator(): Traversable {
        $x = yield "ga" => 1;
        echo "got:$x\n";
        yield "gb" => 2;
        return 99;
    }
}
class ThrowIt implements Iterator {
    public $i = 0;
    function rewind(): void {}
    function valid(): bool { return true; }
    function current(): mixed {
        if ($this->i === 1) throw new Exception("curboom");
        return new D("t{$this->i}");
    }
    function key(): mixed { return "tk{$this->i}"; }
    function next(): void { $this->i++; }
}

function g1() { yield from new It("i"); }
function g2() { yield from new Agg; }
function g3() { $r = yield from new AggGen; var_dump($r); }
function g4() {
    try { yield from new ThrowIt; }
    catch (Exception $e) { echo "gen-caught:", $e->getMessage(), "\n"; }
}
function g5() {
    try { yield from new It("c"); }
    finally { echo "g5-finally\n"; }
}

echo "--- g1 ---\n";
foreach (g1() as $k => $v) echo "$k={$v->tag}\n";
unset($v);

echo "--- g2 ---\n";
foreach (g2() as $k => $v) echo "$k={$v->tag}\n";
unset($v);

echo "--- g3 ---\n";
$gen = g3();
echo $gen->key(), "=", $gen->current(), "\n";
$gen->send("hi");
echo $gen->key(), "=", $gen->current(), "\n";
$gen->next();

echo "--- g4 ---\n";
foreach (g4() as $k => $v) echo "$k={$v->tag}\n";
unset($v);

echo "--- g5 (throw & close) ---\n";
$g = g5();
echo $g->key(), "=", $g->current()->tag, "\n";
try { $g->throw(new Exception("injected")); } catch (Exception $e) { echo "outer:", $e->getMessage(), "\n"; }
unset($g);

$g = g5();
echo "close-at:", $g->key(), "\n";
unset($g);
echo "done\n";
