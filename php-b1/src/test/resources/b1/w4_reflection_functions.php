<?php
declare(strict_types=1);
namespace R;
const LIMIT = 9;
function collect(int|string $a, ?string &$b, int $n = LIMIT, ...$rest): int|string {
    $b = 'bound';
    return $a;
}
class ParentClass { public function action() {} }
class Worker extends ParentClass {
    public function action() {}
    private function secret(int $x): int { return $x + 1; }
    public static function called() { return static::class; }
    public function callback($x) { return function($y) use ($x) { return $x + $y; }; }
}
function metadata() {
    $r = new \ReflectionFunction(__NAMESPACE__ . '\collect');
    var_dump($r->getName(), $r->getShortName(), $r->getNamespaceName(), $r->getNumberOfParameters(),
        $r->getNumberOfRequiredParameters(), $r->isUserDefined(), $r->isVariadic(), (string)$r->getReturnType());
    foreach ($r->getParameters() as $p) {
        echo $p, "\n";
        var_dump($p->getPosition(), $p->allowsNull(), $p->hasType(), $p->isPassedByReference(),
            $p->isVariadic(), $p->isOptional(), $p->isDefaultValueAvailable());
    }
    $p = new \ReflectionParameter(__NAMESPACE__ . '\collect', 'n');
    var_dump($p->getDefaultValue(), $p->isDefaultValueConstant(), $p->getDefaultValueConstantName(),
        $p->getDeclaringFunction()->name, $p->getDeclaringClass());
    foreach ($r->getReturnType()->getTypes() as $t) var_dump($t->getName(), $t->isBuiltin(), $t->allowsNull());
    $b = '';
    var_dump($r->invokeArgs(['b' => &$b, 'a' => 'test']), $b);
}
function methods($w) {
    $m = new \ReflectionMethod($w, 'secret');
    var_dump($m->isPrivate(), $m->getModifiers(), $m->getDeclaringClass()->name,
        $m->invoke($w, '2'), $m->invokeArgs($w, ['x' => 3]));
    $f = $m->getClosure($w);
    var_dump($f(7), (new \ReflectionMethod($w, 'action'))->getPrototype()->class);
    var_dump((new \ReflectionMethod($w, 'called'))->invoke(null));
}
function closures($w) {
    $c = $w->callback(19);
    $f = new \ReflectionFunction($c);
    var_dump($f->isClosure(), $f->isAnonymous(), $f->getClosure() === $c, $f->getClosureThis() === $w,
        $f->getClosureScopeClass()->name, $f->getClosureCalledClass()->name, $f->getClosureUsedVariables(), $f->invoke(3));
    $s = new \ReflectionFunction('strlen');
    var_dump($s->isInternal(), $s->getFileName(), $s->getStartLine(), $s->getEndLine(),
        (string)$s->getReturnType(), $s->getParameters()[0]->name, $s->invoke('abc'));
}
metadata(); methods(new Worker); closures(new Worker);

interface First { function run(); }
interface Second { function run(); }
class Scoped implements First, Second {
    public function run() {}
    public static function factory() { return static function () {}; }
}
class Derived extends Scoped {}
function lateBinding() {
    $method = new \ReflectionMethod(Derived::class, 'run');
    $prototype = $method->getPrototype();
    echo $prototype->class, "\n";
    $c = Derived::factory();
    $f = new \ReflectionFunction($c);
    $called = $f->getClosureCalledClass();
    $scope = $f->getClosureScopeClass();
    echo $called->name, "\n";
    echo $scope->name, "\n";
}
function closureMethod() {
    $identity = fn(int $v) => $v;
    $object = new \ReflectionObject($identity);
    $i = $object->getMethod('__invoke');
    $parameters = $i->getParameters();
    $parameter = $parameters[0];
    echo $parameter->name, "\n";
    $plusOne = fn($x) => $x + 1;
    var_dump($i->invoke($plusOne, 4));
}
function staticMethod() {
    $methodName = Worker::class . '::called';
    $s = \ReflectionMethod::createFromMethodName($methodName);
    var_dump($s->isStatic());
    $factory = $s->getClosure();
    var_dump($factory());
}
lateBinding(); closureMethod(); staticMethod();

#[\Attribute] class Quantity {
    public function __construct(public int $value) {}
}
#[Quantity('11')] class StrictQuantity {}
function reflectiveCoercion() {
    $q = new \ReflectionClass(Quantity::class);
    $instance = $q->newInstance('17');
    var_dump($instance->value);
    $strict = new \ReflectionClass(StrictQuantity::class);
    $a = $strict->getAttributes()[0];
    try { $a->newInstance(); } catch (\TypeError $e) { echo $e->getMessage(), "\n"; }
    $f = new \ReflectionFunction(static fn(int $n) => $n);
    var_dump($f->invoke('23'));
    $ref = new \ReflectionFunction(static function(int $n) { var_dump($n); });
    register_shutdown_function([$ref, 'invoke'], '29');
}
reflectiveCoercion();
