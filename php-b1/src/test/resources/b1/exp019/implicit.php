<?php
interface I {} interface J extends I {}
enum E { case A; } enum BE: string implements J { case A = 'a'; }
class S { public function __toString(): string { return 's'; } }
class MyEx extends RuntimeException {}
class It implements IteratorAggregate { public function getIterator(): Iterator { return new ArrayIterator([]); } }
$inc = unserialize('O:7:"Missing":1:{s:1:"a";i:1;}');
$gen = (function () { yield 1; })();
$vals = [E::A, BE::A, new S, new MyEx, new It, $inc, $gen, fn() => 1, new ArrayObject([]), new DateTime('2020-01-01'), 5, 'S', null, [1]];
foreach ($vals as $k => $v) {
    echo $k, ':',
        (int)($v instanceof UnitEnum), (int)($v instanceof BackedEnum), (int)($v instanceof I), (int)($v instanceof J),
        (int)($v instanceof Stringable), (int)($v instanceof Throwable), (int)($v instanceof Exception), (int)($v instanceof RuntimeException),
        (int)($v instanceof Traversable), (int)($v instanceof IteratorAggregate), (int)($v instanceof Iterator), (int)($v instanceof __PHP_Incomplete_Class),
        (int)($v instanceof Generator), (int)($v instanceof Closure), (int)($v instanceof Countable), (int)($v instanceof ArrayAccess),
        (int)($v instanceof DateTimeInterface), (int)($v instanceof Undeclared), (int)($v instanceof Later), (int)($v instanceof stdClass), "\n";
}
class Later {}
$l = new Later;
echo (int)($l instanceof Later), (int)(E::A instanceof Later), (int)($inc instanceof Missing), "\n";
