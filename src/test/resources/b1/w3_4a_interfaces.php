<?php
// class_implements() order (php-src zend_do_implement_interfaces) and Stringable for __toString
interface A {} interface C {} interface B extends C {} interface D extends B, A {}
class X implements A, B {} class Y implements D {} class Z extends X implements D, Countable { function count(): int { return 0; } }
print_r(class_implements('X')); print_r(class_implements('Y')); print_r(class_implements('Z')); print_r(class_implements('D'));
class S { function __toString(): string { return "s"; } }
print_r(class_implements('S')); var_dump(new S instanceof Stringable);
interface E {} interface F {} interface D2 extends E, F {}
class W implements B, D2 {}
echo implode(",", class_implements('W')), "\n";
interface G extends D2, B {}
echo implode(",", class_implements('G')), "\n";
class V implements G {}
echo implode(",", class_implements('V')), "\n";
class W2 extends W {}
class W3 extends W2 implements F {}
interface H {} class W4 extends W implements H {}
echo implode(",", class_implements('W')), "|", implode(",", class_implements('W2')), "|", implode(",", class_implements('W3')), "|", implode(",", class_implements('W4')), "\n";
