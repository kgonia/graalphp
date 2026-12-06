<?php
// W5-5.1: a lazily linked function is one function before and after its first call: static variables, closure
// and callable identity, Reflection, argument hand-over and #[\NoDiscard] through every kind of call.

class D {
    public function __construct(public string $name) {}
    public function __destruct() { echo "destruct {$this->name}\n"; }
}

function counter() {
    static $n = 0;
    return ++$n;
}

function take($o) { echo "take {$o->name}\n"; }
function takeTwo($a, $b) { echo "take {$a->name} {$b->name}\n"; }
function takeThree($a, $b, $c) { echo "take {$a->name} {$b->name} {$c->name}\n"; }
function bump(&$x) { $x++; }

#[\NoDiscard]
function keep() { return 1; }

function leafSum($a, $b) { return $a + $b; }

trait Counts {
    public function tick() {
        static $t = 0;
        return ++$t;
    }
}
class A { use Counts; }
class B { use Counts; }

class P {
    public function hello() { return static::class; }
    public static function make() { return new static(); }
}
class C extends P {}

// Reflection before the first call: the declared initial value
$r = new ReflectionFunction('counter');
var_dump($r->getStaticVariables());
// first-class callables before and after the first call compare equal to fromCallable
$early = counter(...);
var_dump($early == Closure::fromCallable('counter'));
echo counter(), counter(), "\n";
$late = counter(...);
var_dump($late == $early, $late == Closure::fromCallable('counter'));
var_dump($r->getStaticVariables());
// (calling $early would show a pre-existing B1 gap: a first-class callable's call has statics of its own)
echo call_user_func('counter'), "\n";
$name = 'counter';
echo $name(), "\n";
var_dump((new ReflectionFunction('counter'))->getStaticVariables());

// moved arguments through the stub (string calls, callbacks) and through the linked callable (direct calls)
$f = 'take';
$f(new D('string-call'));
call_user_func('take', new D('cuf'));
take(new D('direct'));
call_user_func_array('takeTwo', [new D('a1'), new D('a2')]);
$f = 'takeThree';
$f(new D('t1'), new D('t2'), new D('t3'));
array_map('take', [new D('map')]);
$x = 1;
$g = 'bump';
$g($x);
bump($x);
echo "x=$x\n";

// #[\NoDiscard] through a string call before the first direct call, then directly
$k = 'keep';
$k();
(void) keep();
keep();
echo "leaf ", leafSum(1, 2), " ", call_user_func('leafSum', 3, 4), "\n";

// trait methods: each using class has its own copy and its own statics
$a = new A();
$b = new B();
echo $a->tick(), $a->tick(), $b->tick(), "\n";
$m = [$a, 'tick'];
echo $m(), "\n";
var_dump($a->tick(...) == Closure::fromCallable([$a, 'tick']));
var_dump($a->tick(...) == Closure::fromCallable([$b, 'tick']));

// late static binding through string callables and direct calls
echo (new C())->hello(), " ", get_class(C::make()), " ", get_class(call_user_func('C::make')), "\n";
echo get_class(call_user_func([C::class, 'make'])), "\n";

// a closure keeps its own statics, created before and after its function's first call
$mk = function () { return function () { static $c = 0; return ++$c; }; };
$c1 = $mk();
$c2 = $mk();
echo $c1(), $c1(), $c2(), "\n";
var_dump((new ReflectionFunction($c1))->getStaticVariables());
echo "done\n";
