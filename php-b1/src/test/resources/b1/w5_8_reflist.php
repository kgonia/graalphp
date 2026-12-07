<?php
$arr = [1, [2]];
[&$a, [&$b]] = $arr;
$a = 10; $b = 20;
var_dump($arr);
$arr = ["one" => 1, "two" => [2]];
["one" => &$a, "two" => [&$b], "three" => &$c] = $arr;
var_dump($arr, $c);
$arr = [1, 2];
list($x, &$y) = $arr;
$y = 99;
var_dump($arr, $x);
$o = new stdClass; $o->list = [1, 2, 3];
[&$first, , &$third] = $o->list;
$first = "f"; $third = "t";
var_dump($o->list);
class K { public static $s = [5, 6]; }
[&$s0] = K::$s;
$s0 = 50;
var_dump(K::$s);
$a = 1; $b = &$a;
$arr = [&$a, &$b];
[&$p, &$q] = $arr;
$p++;
var_dump($a, $b, $q);
