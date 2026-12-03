<?php
// Functions and classes declared by a statement exist once that statement has run.
var_dump(function_exists('later'), function_exists('inner'));

if (!function_exists('later')) {
    function later() { return 'later'; }
}
echo later(), "\n";

if (function_exists('later')) {
    // not declared: the condition is false the second time a file like this one would run
} else {
    function not_declared() {}
}
var_dump(function_exists('not_declared'));

function outer() {
    echo "outer runs\n";
    function inner($x) { return "inner($x)"; }
    class Made { public function hi() { return 'hi from ' . static::class; } }
}
try { inner(1); } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(class_exists('Made', false));
outer();
echo inner(2), "\n";
echo (new Made())->hi(), "\n";
var_dump(function_exists('INNER'), class_exists('made', false));

function factory($kind) {
    if ($kind === 'a') {
        class KindA { const NAME = 'A'; }
        return new KindA();
    }
    class KindB extends Made { const NAME = 'B'; }
    return new KindB();
}
echo get_class(factory('a')), ' ', KindA::NAME, "\n";
echo factory('b')->hi(), ' ', KindB::NAME, "\n";

for ($i = 0; $i < 3; $i++) {
    if ($i === 1) {
        function in_loop() { return 'declared in iteration 1'; }
    }
}
echo in_loop(), "\n";

// a nested function sees no variables of its enclosing function
function enclosing() {
    $secret = 'hidden';
    function sees_nothing() { return isset($secret) ? 'leak' : 'no leak'; }
    return sees_nothing();
}
echo enclosing(), "\n";

// an anonymous class is declared by its first new
function anon($n) {
    $o = new class($n) extends Made {
        public function __construct(public $n) {}
        public function twice() { return $this->n * 2; }
    };
    return $o;
}
$a = anon(3);
$b = anon(4);
echo $a->twice(), ' ', $b->twice(), ' ', get_class($a) === get_class($b) ? 'same class' : 'other class', "\n";
var_dump($a instanceof Made, str_starts_with(get_class($a), "Made@anonymous"));
echo $a->hi() === 'hi from ' . get_class($a) ? "static::class ok\n" : "static::class differs\n";
