<?php
function side($tag, $val = 1) { echo "side:$tag\n"; return $val; }
function trap(string $label, callable $fn) {
    try {
        echo "$label => " . json_encode($fn()) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}
class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
}
function pair($a, $b) { return [$a, $b]; }

$null = null;
$ok = "present";
trap("coalesce-throw", fn() => $null ?? throw new RuntimeException("coal"));
trap("coalesce-ok", fn() => $ok ?? throw new RuntimeException("nope"));
trap("ternary-throw", fn() => false ? 1 : throw new RuntimeException("tern"));
trap("ternary-ok", fn() => true ? 1 : throw new RuntimeException("nope"));
trap("elvis-throw", fn() => 0 ?: throw new RuntimeException("elvis"));
trap("elvis-ok", fn() => 7 ?: throw new RuntimeException("nope"));
trap("or-throw", fn() => false || throw new RuntimeException("or"));
trap("or-ok", fn() => true || throw new RuntimeException("nope"));
trap("and-throw", fn() => true && throw new RuntimeException("and"));
trap("and-ok", fn() => false && throw new RuntimeException("nope"));
trap("match-throw", fn() => match (2) {
    1 => "one",
    default => throw new InvalidArgumentException("match-def"),
});
$arrow = fn() => throw new LogicException("arrow");
trap("arrow-throw", $arrow);
trap("assign-throw", function() {
    $x = throw new RuntimeException("assign");
    return $x;
});
trap("arg-throw", fn() => pair(side("arg1", 10), throw new RuntimeException("arg2")));
trap("non-throwable", fn() => $null ?? throw new stdClass());
trap("non-object", fn() => $null ?? throw "nope");

echo "--- D17 temp cleanup on throw expr ---\n";
try {
    pair(new D("first"), throw new RuntimeException("boom"));
} catch (RuntimeException $e) {
    echo "caught: " . $e->getMessage() . "\n";
}
try {
    $arr = [new D("a1"), throw new RuntimeException("arr-boom")];
} catch (RuntimeException $e) {
    echo "caught: " . $e->getMessage() . "\n";
}
