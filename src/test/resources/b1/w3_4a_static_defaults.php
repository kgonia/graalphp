<?php
// static defaults that are constant expressions are evaluated on the class's first use (zend_update_class_constants),
// not when the class is declared (here hoisted above the define()s)
define('A', 'a-defined-later');
class X { public static $p = A; public static int $n = B + 1; const C = 'c'; public static $q = [X::C, A]; }
define('B', 41);
echo X::$p, " ", X::$n, " ", implode(",", X::$q), "\n";
class P { public static $order = ORDER_P; }
class Q extends P { public static $mine = ORDER_Q; }
define('ORDER_P', 'p');
define('ORDER_Q', 'q');
var_dump(isset(Q::$mine), Q::$order);
var_dump(get_class_vars('X'));
