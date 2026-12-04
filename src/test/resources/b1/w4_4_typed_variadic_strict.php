<?php
declare(strict_types=1);

function trap(string $label, callable $fn) {
    try {
        echo "$label => " . json_encode($fn()) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

function strictInts(int ...$nums) { return $nums; }
function strictFloats(float ...$nums) { return $nums; }

trap("ints-ok", fn() => strictInts(1, 2, 3));
trap("ints-str-fail", fn() => strictInts(1, "2"));
trap("ints-named-fail", fn() => strictInts(1, k: "2"));
trap("floats-widen-ok", fn() => strictFloats(1, 2.5, 3));
trap("floats-str-fail", fn() => strictFloats(1, "2.5"));
