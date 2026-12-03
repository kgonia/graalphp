<?php
// Arrow functions bind the variables they use by value when they are created.
$factor = 3;
$times = fn($x) => $x * $factor;
$factor = 100;
echo $times(2), "\n";

$base = 10;
$add = fn($x) => fn($y) => $x + $y + $base;
echo $add(1)(2), "\n";

// an undefined variable is not bound: the arrow warns when it reads it
$late = fn() => $notYet ?? 'undefined at creation';
$notYet = 'defined now';
echo $late(), "\n";
$warn = fn() => $missing;
var_dump($warn());

// changing a bound copy changes nothing outside
$count = 1;
$inc = fn() => ++$count;
echo $inc(), ' ', $inc(), ' ', $count, "\n";

// arrays and objects are bound by value (objects by handle)
$list = [1, 2];
$push = fn($v) => array_merge($list, [$v]);
$list[] = 99;
var_dump($push(3));
$o = new stdClass();
$o->n = 1;
$touch = fn() => $o->n++;
$touch();
echo $o->n, "\n";

// static arrows and closures; $this in a method's arrow
class Counter {
    private $n = 5;
    public function adder() { return fn($k) => $this->n + $k; }
    public function staticOne() { return static fn() => isset($this) ? 'has this' : 'no this'; }
}
$c = new Counter();
echo $c->adder()(1), ' ', $c->staticOne()(), "\n";

// nested closures' use lists and nested arrows count as uses
$u = 'U';
$v = 'V';
$outer = fn() => function () use ($u) { return $u; };
echo $outer()(), "\n";
$deep = fn() => fn() => fn() => $v;
echo $deep()()(), "\n";

// the bound variables appear in var_dump as "static"
$shown = 'S';
$unused = 'never';
$dump = fn($param) => $shown . $param;
var_dump($dump);

// array_map with arrows over a captured variable
$suffix = '!';
echo implode(',', array_map(fn($w) => strtoupper($w) . $suffix, ['a', 'b'])), "\n";
$sorted = [[3], [1], [2]];
usort($sorted, fn($a, $b) => ($a[0] - $b[0]) * $factor);
echo json_encode($sorted), "\n";
