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

class ConstUnpack {
    public const A = [10, 'x' => 20];
    public const B = [1, ...self::A, 'x' => 30, ...['y' => 40, 50]];
}

class IterArr implements IteratorAggregate {
    public function getIterator(): Traversable {
        yield '5' => 'five';
        yield '05' => 'zero-five';
        yield 'k' => 'override';
    }
}

// Int reindexing & string key overwrite
$a = [10 => 'a', 'k' => 'old', 20 => 'b'];
$b = [0 => 'c', 'k' => 'new', 'z' => 'end'];
show("basic-unpack", fn() => [5 => 'first', ...$a, 'm' => 'mid', ...$b]);
show("const-unpack", fn() => ConstUnpack::B);

// Traversable & Generator unpack
show("iter-unpack", fn() => ['k' => 'orig', 2 => 'two', ...new IterArr()]);
show("gen-unpack", fn() => [1, ...(function() { yield 100 => 'p'; yield 's' => 'q'; })(), 2]);

// Reference preservation & string key overwrite after ref
$rx = 10;
$withRef = [&$rx];
$spreadRef = [...$withRef];
$spreadRef[0] = 77;
echo "ref-preserved => rx=$rx\n";

$ry = 10;
$overRef = ['k' => &$ry, ...['k' => 20]];
echo "ref-overwrite => ry=$ry k={$overRef['k']}\n";

// Non-iterable & invalid key errors
$vint = 123; $vnull = null; $vobj = new stdClass(); $vcl = fn() => 1;
show("err-int", fn() => [...$vint]);
show("err-null", fn() => [...$vnull]);
show("err-obj", fn() => [...$vobj]);
show("err-closure", fn() => [...$vcl]);
show("err-float-key", fn() => [...(function() { yield 1.5 => 'a'; })()]);

// D17 refcounting: throwing mid-array unpack releases earlier elements
echo "--- D17 array unpack throw ---\n";
try {
    $bad = [new D("e1"), ...(function() { yield new D("e2"); throw new RuntimeException("mid"); })()];
} catch (RuntimeException $e) {
    echo "caught: " . $e->getMessage() . "\n";
}

echo "--- D17 array unpack non-iterable ---\n";
try {
    $bad2 = [new D("e3"), ...$vint];
} catch (Error $e) {
    echo "caught-err\n";
}
