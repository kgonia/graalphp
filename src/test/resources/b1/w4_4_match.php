<?php
function trace($label, $val) { echo "eval:$label\n"; return $val; }
function after() { echo "after\n"; return "!"; }

class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
}
class Box { public int $v; public function __construct(int $v) { $this->v = $v; } }

// 1. Strict identity checks
foreach ([0, "0", false, null, 0.0, 1, "1", true, NAN] as $i => $v) {
    $r = match ($v) {
        0 => "int0",
        "0" => "str0",
        false => "boolF",
        null => "null",
        0.0 => "float0",
        1 => "int1",
        "1" => "str1",
        true => "boolT",
        NAN => "nan",
        default => "other",
    };
    echo "strict#$i => $r\n";
}

// 2. Left-to-right condition evaluation & short-circuiting
echo "sc1 => " . match (trace("s1", 2)) {
    trace("c1", 1), trace("c2", 2), trace("c3", 3) => trace("b1", "hit2"),
    trace("c4", 2) => trace("b2", "second"),
    default => trace("bd", "def"),
} . "\n";

// 3. Default arm placed first and middle (still lowest precedence)
echo "def-first => " . match (2) {
    default => "D",
    1 => "one",
    2 => "two",
} . "\n";
echo "def-mid => " . match (9) {
    1 => "one",
    default => "D",
    2 => "two",
} . "\n";

// 4. Objects and arrays
$b1 = new Box(1);
$b2 = new Box(1);
echo "obj => " . match ($b1) {
    $b2 => "b2",
    $b1 => "b1",
    default => "none",
} . "\n";
echo "arr => " . match ([1, "a"]) {
    [1, "b"] => "b",
    [1, "a"] => "a",
} . "\n";

// 5. Nested match
$outer = match (2) {
    1 => "one",
    2 => match ("x") {
        "y" => "2y",
        "x" => "2x",
    },
};
echo "nested => $outer\n";

// 6. UnhandledMatchError formatting and lines
$unhandledCases = [
    null,
    true,
    false,
    42,
    -7,
    1.0,
    3.5,
    INF,
    -INF,
    NAN,
    "abc",
    "a'b\\c\nd\te",
    "0123456789abcdef",
    "0123456789abcdefg",
    [1, 2],
    new stdClass(),
    new Box(5),
    fn() => 1,
];
foreach ($unhandledCases as $i => $v) {
    try {
        match ($v) {
            999 => "never",
            "zzz" => "never",
        };
    } catch (UnhandledMatchError $e) {
        echo "ume#$i => " . $e->getMessage() . " @" . $e->getLine() . "\n";
    }
}

// Empty match error line (subject line)
try {
    $emptySubj = 123;
    match (
        $emptySubj
    ) {};
} catch (UnhandledMatchError $e) {
    echo "empty => " . $e->getMessage() . " @" . $e->getLine() . "\n";
}

// Dynamic condition error line (last condition line)
$dyn = 5;
try {
    match (1) {
        $dyn => "five",
        $dyn + 1 => "six",
    };
} catch (UnhandledMatchError $e) {
    echo "dyn-line => " . $e->getMessage() . " @" . $e->getLine() . "\n";
}

// 7. D17 destructor timing
echo "--- D17 match subject ---\n";
$res = match (new D("subj")) {
    default => "ok",
} . after();
echo "res=$res\n";

echo "--- D17 match unhandled ---\n";
try {
    match (new D("unh")) {
        1 => "one",
    };
} catch (UnhandledMatchError $e) {
    echo "caught: " . $e->getMessage() . "\n";
}

echo "--- D17 match cond throws ---\n";
function boom() { throw new RuntimeException("cond-boom"); }
try {
    match (new D("cthr")) {
        boom() => "x",
    };
} catch (RuntimeException $e) {
    echo "caught: " . $e->getMessage() . "\n";
}

// 8. Large match (budget 220 fragmentation)
function bigMatch($k) {
    return match ($k) {
        0 => "v0", 1 => "v1", 2 => "v2", 3 => "v3", 4 => "v4",
        5 => "v5", 6 => "v6", 7 => "v7", 8 => "v8", 9 => "v9",
        10 => "v10", 11 => "v11", 12 => "v12", 13 => "v13", 14 => "v14",
        15 => "v15", 16 => "v16", 17 => "v17", 18 => "v18", 19 => "v19",
        20 => "v20", 21 => "v21", 22 => "v22", 23 => "v23", 24 => "v24",
        25 => "v25", 26 => "v26", 27 => "v27", 28 => "v28", 29 => "v29",
        default => "vdef",
    };
}
echo "big => " . bigMatch(0) . "," . bigMatch(15) . "," . bigMatch(29) . "," . bigMatch(99) . "\n";
