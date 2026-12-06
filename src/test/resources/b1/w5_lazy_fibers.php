<?php
// W5-5.1: a fast function's calls inside a fiber run its fiber body, linked by the first such call; a function
// called normally first and inside a fiber later, one first called inside a fiber, nested suspends, three fixed
// arguments, defaults, by-reference parameters and a cycle parked with the fiber.

class Node {
    public $next;
    public function __construct(public string $name) {}
    public function __destruct() { echo "destruct {$this->name}\n"; }
}

function add($a, $b) { return $a + $b; }
function three($a, $b, $c) { return "$a-$b-$c"; }
function withDefault($a, $b = 10) { return $a * $b; }
function inc(&$x) { $x++; }
function suspendWith($v) {
    $got = Fiber::suspend($v);
    return "resumed with $got";
}
function nested($depth) {
    if ($depth === 0) return suspendWith('deep');
    $local = "level $depth";
    $r = nested($depth - 1);
    return "$local / $r";
}
function cycle() {
    $n = new Node('cycle');
    $n->next = $n;
    Fiber::suspend('parked');
    return 'cycle done';
}

echo add(1, 2), " ", three(1, 2, 3), " ", withDefault(2), "\n";

$fiber = new Fiber(function () {
    echo add(3, 4), " ", three('x', 'y', 'z'), " ", withDefault(3), " ", withDefault(3, 3), "\n";
    $y = 1;
    inc($y);
    echo "y=$y\n";
    echo nested(2), "\n";
    echo suspendWith('second'), "\n";
    return 'fiber result';
});
var_dump($fiber->start());
var_dump($fiber->resume('one'));
$fiber->resume('two');
var_dump($fiber->getReturn());

// first called inside a fiber, then outside
function late($v) { return "late $v"; }
$f2 = new Fiber(function () {
    echo late('in'), "\n";
    echo Fiber::suspend(late('suspended')), "\n";
});
var_dump($f2->start());
$f2->resume('back');
echo late('out'), "\n";

$f3 = new Fiber(function () { return cycle(); });
var_dump($f3->start());
gc_collect_cycles();
echo "collected while parked\n";
$f3->resume();
var_dump($f3->getReturn());
gc_collect_cycles();
echo "done\n";
