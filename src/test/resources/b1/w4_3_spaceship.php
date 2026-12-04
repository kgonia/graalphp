<?php
class A { public function __construct(public $x, public $y = 0) {} }
class B { public function __construct(public $x) {} }
class S { public function __toString(): string { return "20"; } }
class ConstCmp {
    public const C1 = 1 <=> 2;
    public const C2 = 2 <=> 2;
    public const C3 = 3 <=> 2;
}

$pairs = [
    ["int-lt", 1, 2],
    ["int-eq", 5, 5],
    ["int-gt", 9, 2],
    ["int-float", 2, 2.0],
    ["float-lt", 1.5, 2.5],
    ["nan-nan", NAN, NAN],
    ["nan-1", NAN, 1],
    ["1-nan", 1, NAN],
    ["nan-true", NAN, true],
    ["nan-false", NAN, false],
    ["nan-null", NAN, null],
    ["null-nan", null, NAN],
    ["nan-a", NAN, 'a'],
    ["a-nan", 'a', NAN],
    ["nan-Z", NAN, 'Z'],
    ["Z-nan", 'Z', NAN],
    ["str-az", 'a', 'z'],
    ["str-za", 'z', 'a'],
    ["str-eq", 'abc', 'abc'],
    ["numstr-10-2", '10', '2'],
    ["numstr-1e2-100", '1e2', '100'],
    ["numstr-10-10a", '10', '10a'],
    ["int-str-1-a", 1, 'a'],
    ["int-str-0-empty", 0, ''],
    ["null-empty", null, ''],
    ["null-0", null, 0],
    ["null-false", null, false],
    ["null-arr", null, []],
    ["bool-tf", true, false],
    ["arr-lt", [1, 2], [1, 3]],
    ["arr-len", [1], [1, 2]],
    ["arr-key", ['a' => 1], ['b' => 1]],
    ["arr-nan", [1, NAN], [1, NAN]],
    ["obj-same-lt", new A(1, 2), new A(1, 3)],
    ["obj-same-eq", new A(1, 2), new A(1, 2)],
    ["obj-diff", new A(1), new B(1)],
    ["obj-int", new A(1), 1],
    ["obj-str-no", new A(1), "abc"],
    ["obj-str-yes", new S(), "100"],
    ["obj-bool", new A(1), true],
    ["obj-null", new A(1), null],
    ["obj-arr", new A(1), [1]],
];

foreach ($pairs as [$label, $l, $r]) {
    $res = $l <=> $r;
    echo "$label => $res (" . gettype($res) . ")\n";
}

echo "const => " . ConstCmp::C1 . "," . ConstCmp::C2 . "," . ConstCmp::C3 . "\n";

// usort with <=>
$nums = [5, 1, 4, 2, 3];
usort($nums, fn($a, $b) => $a <=> $b);
echo "usort-int => " . implode(',', $nums) . "\n";

$objs = [new A(3), new A(1), new A(2)];
usort($objs, fn($a, $b) => $a->x <=> $b->x);
echo "usort-obj => " . implode(',', array_map(fn($o) => $o->x, $objs)) . "\n";
