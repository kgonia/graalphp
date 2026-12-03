<?php
class Bag implements ArrayAccess, Countable, IteratorAggregate {
    private $items = [];
    public function offsetExists($k): bool { echo "exists($k) "; return isset($this->items[$k]); }
    public function offsetGet($k): mixed { echo "get($k) "; return $this->items[$k] ?? null; }
    public function offsetSet($k, $v): void { echo "set(" . var_export($k, true) . ") "; if ($k === null) $this->items[] = $v; else $this->items[$k] = $v; }
    public function offsetUnset($k): void { echo "unset($k) "; unset($this->items[$k]); }
    public function count(): int { return count($this->items); }
    public function getIterator(): Iterator { yield from $this->items; }
}
$b = new Bag;
$b['a'] = 1; $b[] = 2; $b['c'] = null;
echo "\n";
echo $b['a'], "\n";
var_dump(isset($b['a']), isset($b['c']), isset($b['zz']), empty($b['a']), empty($b['c']));
unset($b['a']);
echo "\n", count($b), " ", sizeof($b), "\n";
var_dump($b['nope']);
$b['n'] = 5;
$b['n'] += 2;
echo "\n";
echo $b['n'] ?? 'def', " ", $b['missing'] ?? 'def', "\n";
foreach ($b as $k => $v) { echo "$k=", var_export($v, true), " "; }
echo "\n";
class Range implements Iterator {
    private $i;
    public function __construct(private int $from, private int $to) { $this->i = $from; }
    public function current(): mixed { echo "[cur]"; return $this->i * 10; }
    public function key(): mixed { echo "[key]"; return "k" . $this->i; }
    public function next(): void { echo "[next]"; $this->i++; }
    public function rewind(): void { echo "[rewind]"; $this->i = $this->from; }
    public function valid(): bool { echo "[valid]"; return $this->i <= $this->to; }
}
foreach (new Range(1, 3) as $k => $v) echo " $k:$v\n";
foreach (new Range(5, 4) as $v) echo "never\n";
echo "\n";
foreach (new Range(1, 2) as $v) { echo " $v"; break; }
echo "\n";
class Nested implements IteratorAggregate {
    public function getIterator(): Traversable { return new Bag2; }
}
class Bag2 implements IteratorAggregate {
    public function getIterator(): Generator { yield 'x' => 1; yield 'y' => 2; }
}
foreach (new Nested as $k => $v) echo "$k$v ";
echo "\n";
class Plain { public $a = 1; protected $b = 2; private $c = 3; public $d = 4;
    function iter() { foreach ($this as $k => $v) echo "$k=$v "; echo "\n"; } }
$p = new Plain; $p->e = 5;
foreach ($p as $k => $v) echo "$k=$v ";
echo "\n";
$p->iter();
foreach ($p as $k => &$v) { if (is_int($v)) $v *= 2; } unset($v);
var_dump($p);
class Name implements Stringable { function __toString(): string { return "named"; } }
class Auto { function __toString() { return "auto"; } }
var_dump(new Auto instanceof Stringable, (string) new Name, "x" . new Auto, strlen(new Name));
echo implode(",", iterator_to_array(new Range(1, 2))), "\n";
echo iterator_count((function () { yield 1; yield 2; yield 3; })()), " ", iterator_count([1, 2]), " ", iterator_apply(new Range(1, 3), function () { echo "."; return true; }), "\n";
var_dump(iterator_to_array(new Range(1, 2), false));
$rg = new Range(1, 2); try { foreach ($rg as &$r) {} } catch (Error $e) { echo $e->getMessage(), "\n"; }
class BadAgg implements IteratorAggregate { function getIterator(): Traversable { return new Plain; } }
class Cnt implements Countable { function count(): int { return 42; } }
var_dump(count(new Cnt));
try { count(new Plain); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { $p[0] = 1; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { echo $p[0]; } catch (Error $e) { echo $e->getMessage(), "\n"; }
class Inv { function __invoke($x) { return $x * 2; } }
$inv = new Inv;
echo $inv(4), " ", call_user_func($inv, 5), " ", implode(",", array_map($inv, [1, 2])), "\n";
var_dump(is_callable($inv), is_callable(new Plain));
try { foreach (new BadAgg as $v) {} } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
class Inner2 implements Iterator {
    private $k = 0;
    function current(): mixed { return new ArrayAccessless($this->k); }
    function key(): mixed { return $this->k; }
    function next(): void { $this->k++; }
    function rewind(): void { $this->k = 0; }
    function valid(): bool { return $this->k < 2; }
}
class ArrayAccessless { function __construct(public $n) {} function __destruct() { echo "free{$this->n} "; } }
foreach (new Inner2 as $k => $o) echo "[$k:{$o->n}] ";
echo "\n";
function gen() { foreach (new Inner2 as $k => $o) yield $k => $o->n; }
foreach (gen() as $k => $n) echo "$k=$n ";
echo "\nend\n";
