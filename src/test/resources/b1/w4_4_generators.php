<?php
function j($v) { return json_encode($v); }

class Box {
    public $p;
    public function __construct($p) { $this->p = $p; }
    public function add($a, $b = 10) { return $this->p + $a + $b; }
}
function f3($a, $b = 20, $c = 30) { return [$a, $b, $c]; }

// 1. yield in match (subject, conditions, arm body, unhandled)
function genMatch() {
    $r1 = match (yield "subj") {
        (yield "c1") => yield "arm1",
        (yield "c2") => yield "arm2",
        default => "def",
    };
    yield "r1:$r1";
    try {
        match (yield "u-subj") {
            (yield "u-c1") => "never",
        };
    } catch (UnhandledMatchError $e) {
        yield "ume:" . $e->getMessage();
    }
}
$g = genMatch();
echo "m1:" . $g->current() . "\n";
echo "m2:" . $g->send(2) . "\n";
echo "m3:" . $g->send(1) . "\n";
echo "m4:" . $g->send(2) . "\n";
echo "m5:" . $g->send("matched2") . "\n";
echo "m6:" . $g->next() . $g->current() . "\n";
echo "m7:" . $g->send(99) . "\n";
echo "m8:" . $g->send(1) . "\n";

// 2. yield in named args
function genNamed() {
    $res = f3(c: yield "c", a: yield "a");
    yield j($res);
}
$g = genNamed();
echo "n1:" . $g->current() . "\n";
echo "n2:" . $g->send(300) . "\n";
echo "n3:" . $g->send(100) . "\n";

// 3. yield in nullsafe (both null & non-null)
function genNullsafe() {
    $r1 = (yield "obj1")?->add(yield "arg1");
    yield "ns1:" . j($r1);
    $r2 = (yield "obj2")?->add(b: yield "arg2b", a: yield "arg2a");
    yield "ns2:" . j($r2);
}
$g = genNullsafe();
echo "ns-a:" . $g->current() . "\n";
echo "ns-b:" . $g->send(null) . "\n"; // must skip yield "arg1"!
$g->next();
echo "ns-c:" . $g->current() . "\n";
echo "ns-d:" . $g->send(new Box(5)) . "\n";
echo "ns-e:" . $g->send(20) . "\n";
echo "ns-f:" . $g->send(3) . "\n";

// 4. yield in throw expr
function genThrow() {
    try {
        $x = null ?? throw (yield "ex");
    } catch (RuntimeException $e) {
        yield "caught:" . $e->getMessage();
    }
}
$g = genThrow();
echo "t1:" . $g->current() . "\n";
echo "t2:" . $g->send(new RuntimeException("from-yield")) . "\n";

// 5. yield in CallableConvert
function genConvert() {
    $fn = (yield "recv")->{yield "meth"}(...);
    yield "cc:" . $fn(4, 5);
}
$g = genConvert();
echo "cc1:" . $g->current() . "\n";
echo "cc2:" . $g->send(new Box(100)) . "\n";
echo "cc3:" . $g->send("add") . "\n";

// 6. Generator function with typed variadic parameter
function genTyped(int ...$xs) {
    foreach ($xs as $k => $v) yield "$k:$v";
}
echo "gt-ok => " . j(iterator_to_array(genTyped(1, "2", k: 3))) . "\n";
try {
    $bad = genTyped(1, "nope");
    echo "gt-created\n";
    $bad->current();
} catch (TypeError $e) {
    echo "gt-err => " . $e->getMessage() . "\n";
}
