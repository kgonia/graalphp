<?php
function show($label, $fn) {
    try {
        $r = $fn();
        echo "$label => " . json_encode($r) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

class D {
    public function __construct(public string $tag) {}
    public function __destruct() { echo "~{$this->tag}\n"; }
}

function f3($a, $b = 20, $c = 30) { return [$a, $b, $c]; }
function fv($first, ...$rest) { return [$first, $rest]; }
function fref(&$x) { $x = 99; return $x; }

class Box {
    public $items;
    public function __construct(...$xs) { $this->items = $xs; }
    public function add($a, $b, $c) { return $a + $b + $c; }
    public static function mul($a, $b, $c) { return $a * $b * $c; }
    public function __call($name, $args) { return [$name, $args]; }
    public static function __callStatic($name, $args) { return ["S:$name", $args]; }
}

class SimpleIter implements Iterator {
    private array $k = ['0', 'b'];
    private array $v = [7, 8];
    private int $i = 0;
    public function rewind(): void { $this->i = 0; }
    public function valid(): bool { return $this->i < count($this->v); }
    public function current(): mixed { return $this->v[$this->i]; }
    public function key(): mixed { return $this->k[$this->i]; }
    public function next(): void { $this->i++; }
}

class SimpleAgg implements IteratorAggregate {
    public function getIterator(): Traversable {
        yield 10;
        yield 20;
    }
}

// Positional + multiple unpacks across call kinds
show("fn-multi", fn() => f3(1, ...[2], ...[3]));
show("fn-empty", fn() => f3(1, ...[], ...[]));
$box = new Box(1, ...[2, 3], ...[4]);
show("ctor-unpack", fn() => $box->items);
$cls = Box::class;
show("dyn-ctor-unpack", fn() => (new $cls(...[5, 6]))->items);
show("std-ctor-unpack", fn() => get_class(new stdClass(...[1, 2])));
show("method-unpack", fn() => $box->add(1, ...[2, 3]));
show("static-unpack", fn() => Box::mul(2, ...[3, 4]));
$cl = fn($a, $b, $c) => $a . "-" . $b . "-" . $c;
show("closure-unpack", fn() => $cl(...['x', 'y'], ...['z']));
$dyn = 'f3';
show("dyn-call-unpack", fn() => $dyn(1, ...[2, 3]));
show("cuf-unpack", fn() => call_user_func('f3', 1, ...[2, 3]));
show("builtin-unpack", fn() => array_merge(...[[1, 2], [3, 4]]));

// Named arguments via string keys in unpacked arrays & Traversables
show("named-reorder", fn() => f3(...['c' => 3, 'a' => 1]));
show("named-then-unpack", fn() => f3(...['a' => 1], ...[2]));
show("variadic-named", fn() => fv(1, ...['x' => 2, 'y' => 3]));
show("magic-call-named", fn() => $box->ghost(1, ...['a' => 2, 'b' => 3]));
show("magic-static-named", fn() => Box::sghost(1, ...['k' => 9]));
show("iter-named", fn() => f3(...new SimpleIter()));
show("agg-unpack", fn() => f3(1, ...new SimpleAgg()));
show("gen-unpack", fn() => f3(...(function() { yield 4; yield 'c' => 6; })()));

// Errors
$vint = 123; $vnull = null; $vobj = new stdClass();
show("err-int", fn() => f3(...$vint));
show("err-null", fn() => f3(...$vnull));
show("err-obj", fn() => f3(...$vobj));
show("err-std-named", fn() => new stdClass(...['x' => 1]));
show("err-pos-after-named", fn() => f3(...['a' => 1, 2]));
show("err-dup-named", fn() => f3(...['a' => 1], ...['a' => 2]));
show("err-pos-dup-named", fn() => f3(1, ...['a' => 2]));
show("err-unknown-named", fn() => f3(...['z' => 1]));
show("err-hole-req", fn() => f3(...['b' => 2], ...[1]));
show("err-bad-key", fn() => f3(...(function() { yield 1.5 => 7; })()));

// By-reference parameters with unpack
$ra = [1]; $raCopy = $ra;
show("ref-var-cow", fn() => [fref(...$ra), $ra[0], $raCopy[0]]);
show("ref-temp", fn() => fref(...[1]));
$genRef = (function() { yield 1; })();
show("ref-gen", fn() => fref(...$genRef));

// D17 refcounting: inside-callee release + throwing later arg/unpack
echo "--- D17 inside callee ---\n";
function dropParam($x) { $x = null; echo "inside\n"; }
dropParam(...[new D("moved")]);
echo "after\n";

echo "--- D17 throw in later unpack ---\n";
function boom() { throw new RuntimeException("boom"); }
try {
    f3(...[new D("u1"), new D("u2")], ...boom());
} catch (RuntimeException $e) {
    echo "caught: " . $e->getMessage() . "\n";
}

echo "--- D17 throw in non-iterable after earlier arg ---\n";
try {
    f3(new D("p1"), ...$vint);
} catch (TypeError $e) {
    echo "caught-te\n";
}
