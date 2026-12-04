<?php
function j($v) { return json_encode($v); }
function trap(string $label, callable $fn) {
    try {
        echo "$label => " . j($fn()) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
}
class Box { public int $v; public function __construct(int $v) { $this->v = $v; } }
class SubBox extends Box {}
class Holder {
    public function collect(self ...$items) { return count($items); }
}

function sumInts(int ...$nums) { return $nums; }
function unionVals(string|int|Box ...$items) { return count($items); }
function nullableInts(?int ...$xs) { return $xs; }
function tagged(string $tag, int|float ...$vals) { return [$tag, $vals]; }
function boxes(Box ...$bs) { return array_map(fn($b) => $b->v, $bs); }
function coerceRefs(int &...$nums) {
    $out = [];
    foreach ($nums as $k => $v) $out[$k] = $v;
    return $out;
}
function mixedCleanup(D|int ...$xs) { return count($xs); }

// 1. Weak coercion & valid calls
trap("empty", fn() => sumInts());
trap("ints-weak", fn() => sumInts(1, "2", true, 3.0));
trap("ints-fail-pos1", fn() => sumInts("bad"));
trap("ints-fail-pos3", fn() => sumInts(1, 2, "bad"));
trap("union-ok", fn() => unionVals("a", 1, new SubBox(2)));
trap("union-fail", fn() => unionVals("a", []));
trap("nullable-ok", fn() => nullableInts(1, null, "3"));
trap("nullable-fail", fn() => nullableInts(null, "nope"));
trap("tagged-ok", fn() => tagged("t", 1, 2.5, "3"));
trap("tagged-fail", fn() => tagged("t", 1, []));
trap("boxes-ok", fn() => boxes(new Box(1), new SubBox(2)));
trap("boxes-fail", fn() => boxes(new Box(1), new stdClass()));
$h = new Holder();
trap("self-ok", fn() => $h->collect(new Holder()));
trap("self-fail", fn() => $h->collect(new Box(1)));

// 2. Named args & unpacking into typed variadic (exact Argument #)
trap("named-ok", fn() => sumInts(a: 1, b: "2"));
trap("named-fail-first", fn() => sumInts(a: "bad"));
trap("named-fail-second", fn() => sumInts(a: 1, b: "bad"));
trap("mixed-named-fail", fn() => tagged("t", 10, 20, k1: 30, k2: "bad"));
trap("unpack-ok", fn() => sumInts(...[1, "2", "k" => 3]));
trap("unpack-fail", fn() => sumInts(1, ...["2", "bad"]));
function gen() { yield 1; yield "2"; yield "nope"; }
trap("gen-fail", fn() => sumInts(...gen()));

// 3. By-ref typed variadic coercion in-place
$a = "10"; $b = "20";
trap("ref-ok", function() use (&$a, &$b) {
    $r = coerceRefs($a, x: $b);
    return [$r, gettype($a), $a, gettype($b), $b];
});
$c = "5"; $d = "nope";
trap("ref-fail", function() use (&$c, &$d) {
    return coerceRefs($c, $d);
});
echo "after-ref-fail => " . j([gettype($c), $c, gettype($d), $d]) . "\n";

// 4. D17 cleanup when variadic element k fails type check
echo "--- D17 variadic type fail ---\n";
try {
    mixedCleanup(new D("v1"), new D("v2"), "bad");
} catch (TypeError $e) {
    echo "caught: " . $e->getMessage() . "\n";
}
