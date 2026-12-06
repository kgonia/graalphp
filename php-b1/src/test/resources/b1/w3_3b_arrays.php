<?php
// The set operations with user callbacks (their comparison order, results' conversion, element order, errors),
// array_multisort(), array_walk_recursive(), array_merge_recursive() and array_replace_recursive().

function show($label, $value) { echo $label, ': ', json_encode($value), "\n"; }
function cmp($a, $b) { return $a < $b ? -1 : ($a > $b ? 1 : 0); }
function loud($a, $b) { echo "($a,$b)"; return cmp($a, $b); }
function lowerCmp($a, $b) { return strcmp(strtolower($a), strtolower($b)); }

echo "-- array_udiff / array_uintersect\n";
$a = ['a' => 'green', 'b' => 'brown', 'c' => 'blue', 'red', 'GREEN'];
$b = ['a' => 'GREEN', 'B' => 'brown', 'yellow', 'red'];
show('udiff', array_udiff($a, $b, 'lowerCmp'));
show('uintersect', array_uintersect($a, $b, 'lowerCmp'));
show('udiff loud', array_udiff([5, 3, 1, 4], [4, 2], 'loud'));
echo "\n";
show('uintersect loud', array_uintersect([5, 3, 1, 4, 3], [4, 3, 9], [3, 4, 4], 'loud'));
echo "\n";
show('udiff closure', array_udiff([1.5, 2.5, 3.5], [2.5], fn($x, $y) => cmp($x, $y)));
show('udiff of one', array_udiff([3, 1, 2], 'cmp'));
show('uintersect empty', array_uintersect([], [1, 2], 'cmp'));
show('udiff float results', array_udiff([1, 2, 3], [2], fn($x, $y) => ($x - $y) / 10));
show('udiff string results', array_udiff([1, 2, 3], [2], fn($x, $y) => (string) ($x - $y)));

echo "-- the key forms\n";
$k1 = ['blue' => 1, 'red' => 2, 'green' => 3, 'purple' => 4, 10 => 'ten'];
$k2 = ['green' => 5, 'BLUE' => 6, 'yellow' => 7, 'cyan' => 8, '10' => 'x'];
show('diff_ukey', array_diff_ukey($k1, $k2, 'lowerCmp'));
show('intersect_ukey', array_intersect_ukey($k1, $k2, 'lowerCmp'));
show('diff_uassoc', array_diff_uassoc(['a' => 'x', 'b' => 'y', 'c' => 'z'], ['A' => 'x', 'b' => 'Y', 'c' => 'z'], 'lowerCmp'));
show('intersect_uassoc', array_intersect_uassoc(['a' => 'x', 'b' => 'y', 'c' => 'z'], ['A' => 'x', 'b' => 'Y', 'c' => 'z'], 'lowerCmp'));
show('udiff_uassoc', array_udiff_uassoc(['a' => 'x', 'b' => 'y', 'c' => 'z'], ['A' => 'X', 'b' => 'Y', 'c' => 'q'], 'lowerCmp', 'lowerCmp'));
show('uintersect_uassoc', array_uintersect_uassoc(['a' => 'x', 'b' => 'y', 'c' => 'z'], ['A' => 'X', 'b' => 'Y', 'c' => 'q'], 'lowerCmp', 'strcmp'));
// php-src's quirk: the third array's key comparisons after equal values run the data callback
$data = function ($x, $y) { echo "d($x,$y)"; return strcmp($x, $y); };
$keys = function ($x, $y) { echo "k($x,$y)"; return strcmp($x, $y); };
show(' uintersect_uassoc 3', array_uintersect_uassoc(['a' => '1', 'b' => '2'], ['a' => '1', 'b' => '2'], ['a' => '1', 'b' => '3'], $data, $keys));
show(' udiff_uassoc 3', array_udiff_uassoc(['a' => '1', 'b' => '2'], ['a' => '1', 'c' => '2'], ['b' => '2'], $data, $keys));
show('udiff_assoc', array_udiff_assoc(['a' => 'A', 'b' => 'B', 0 => 'zero'], ['a' => 'a', 'b' => 'b', 0 => 'ZERO'], 'strcasecmp'));
show('uintersect_assoc', array_uintersect_assoc(['a' => 'A', 'b' => 'B', 0 => 'zero'], ['a' => 'a', 'b' => 'c', 0 => 'ZERO'], 'strcasecmp'));
show('udiff_assoc bool', array_udiff_assoc([1, 2, 3], [1, 5, 3], fn($x, $y) => $x == $y ? false : true));

echo "-- bool results: deprecated once, false retried swapped\n";
show('udiff bool', array_udiff([3, 1, 2], [2], fn($x, $y) => $x > $y));
show('uintersect bool', array_uintersect([3, 1, 2], [2, 3], fn($x, $y) => $x > $y));

echo "-- references and keys\n";
$x = 1;
$refs = [&$x, 2, 'k' => 3];
$r = array_udiff($refs, [2], 'cmp');
$x = 99;
show('reference kept', $r);
$r[] = 'next';
show('next key', array_keys($r));
$r2 = array_udiff_assoc($refs, [5 => 1], 'cmp');
$x = 7;
show('keyed reference kept', $r2);

echo "-- errors\n";
try { array_udiff([1]); } catch (ArgumentCountError $e) { echo 'ArgumentCountError: ', $e->getMessage(), "\n"; }
try { array_udiff_uassoc([1], 'cmp'); } catch (ArgumentCountError $e) { echo 'ArgumentCountError: ', $e->getMessage(), "\n"; }
try { array_udiff([1], [2], 'nope'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_udiff_uassoc([1], [2], 'cmp', 'nope'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_udiff_uassoc([1], [2], 'nope', 'cmp'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_diff_ukey([1], [1], [2]); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_udiff([1], 'x', 'cmp'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_udiff('x', [1], 'cmp'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_udiff_assoc([1], 'x', 'cmp'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_uintersect_assoc([1], [1], 'nope'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { array_udiff([3, 1, 2], 'x', 'loud'); } catch (TypeError $e) { echo "\nTypeError: ", $e->getMessage(), "\n"; }
$thrower = function ($p, $q) { if ($p == 2 || $q == 2) throw new Exception("no $p $q"); return cmp($p, $q); };
try { array_udiff([1, 2, 3], [4], $thrower); } catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }
try { array_udiff_assoc([1, 2, 3], [1, 2], $thrower); } catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }

echo "-- array_multisort\n";
$data1 = [3, 1, 2, 1];
$data2 = ['c', 'a', 'b', 'z'];
var_dump(array_multisort($data1, $data2));
show('first', $data1);
show('second', $data2);
$d1 = [10, 100, 100, 0];
$d2 = [1, 3, 2, 4];
array_multisort($d1, SORT_DESC, $d2, SORT_ASC);
show('desc/asc', [$d1, $d2]);
$keyed = ['x' => 3, 5 => 1, 'y' => 2, 9 => 0];
array_multisort($keyed);
show('keys', $keyed);
$keyed[] = 'appended';
show('appended', array_keys($keyed));
$strings = ['b10', 'B2', 'a1', 'b1'];
$copy = $strings;
array_multisort($strings, SORT_STRING | SORT_FLAG_CASE);
show('string case', $strings);
array_multisort($copy, SORT_NATURAL, SORT_DESC);
show('natural desc', $copy);
$mixed = ['10', 9, '9a', 1.5, true];
array_multisort($mixed, SORT_NUMERIC);
show('numeric', $mixed);
$byValue = [3, 1, 2];
$names = ['three', 'one', 'two'];
array_multisort([3, 1, 2], $names);
show('first by value', $names);
$y = 'shared';
$withRef = [2, 1];
$other = [&$y, 'plain'];
array_multisort($withRef, $other);
$y = 'changed';
show('reference moved', $other);
$empty1 = [];
$empty2 = [];
var_dump(array_multisort($empty1, $empty2));
$one = [3, 1, 2];
array_multisort($one, $one);
show('twice', $one);
try { $p = [1]; array_multisort($p, 'x'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { $p = [1]; array_multisort($p, SORT_ASC, SORT_DESC); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { $p = [1]; array_multisort($p, SORT_STRING, SORT_NUMERIC); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { $p = [1]; array_multisort($p, 99); } catch (ValueError $e) { echo 'ValueError: ', $e->getMessage(), "\n"; }
try { $p = [1]; $q = [1, 2]; array_multisort($p, $q); } catch (ValueError $e) { echo 'ValueError: ', $e->getMessage(), "\n"; }
try { array_multisort(SORT_ASC); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }

echo "-- array_walk_recursive\n";
$tree = ['a' => 1, 'b' => ['c' => 2, 'd' => ['e' => 3]], 'f' => 4];
var_dump(array_walk_recursive($tree, function (&$v, $k, $mul) { echo "$k "; $v = $v * $mul; }, 10));
echo "\n";
show('tree', $tree);
$copyTree = $tree;
array_walk_recursive($copyTree, function (&$v) { $v = -$v; });
show('copy changed', $copyTree);
show('original kept', $tree);
array_walk_recursive($tree, function ($v, $k) { echo "$k=$v "; });
echo "\n";
$deep = [[[[1]]], [2, [3]]];
$sum = 0;
array_walk_recursive($deep, function ($v) use (&$sum) { $sum += $v; });
show('sum', $sum);
$w = [1, [2, 3], 4];
try {
    array_walk_recursive($w, function (&$v) { if ($v == 3) throw new Exception('stop at 3'); $v *= 100; });
} catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }
show('walked until', $w);
try { $s = 'str'; array_walk_recursive($s, 'cmp'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
try { $l = [1]; array_walk_recursive($l, 'nope'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }

echo "-- array_merge_recursive\n";
$m1 = ['color' => ['favorite' => 'red'], 5, 'x' => 'one', 'n' => null];
$m2 = [10, 'color' => ['favorite' => 'green', 'blue'], 'x' => 'two', 'n' => 'filled', 'new' => [1]];
show('merged', array_merge_recursive($m1, $m2));
show('three', array_merge_recursive(['a' => 1], ['a' => 2], ['a' => [3, 4]], ['b' => 5]));
show('nested strings', array_merge_recursive(['a' => ['b' => ['c' => 1]]], ['a' => ['b' => ['c' => 2, 'd' => 3]]]));
show('lists', array_merge_recursive([1, 2], [3], [4 => 5]));
show('none', array_merge_recursive());
show('one', array_merge_recursive([3 => 'x', 'k' => 'v']));
$v = 'value';
$withRef = ['k' => &$v, 'l' => [1]];
$merged = array_merge_recursive($withRef, ['k' => 'more', 'l' => [2]]);
$v = 'changed';
show('reference unwrapped', $merged);
show('reference source', $withRef);
$nullRef = null;
$refToNull = ['k' => &$nullRef];
show('reference to null', array_merge_recursive($refToNull, ['k' => 'x']));
try { array_merge_recursive([1], 'x'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }

echo "-- array_replace_recursive\n";
$base = ['citrus' => ['orange'], 'berries' => ['blackberry', 'raspberry'], 'k' => 'v', 9 => [1, 2]];
$replacements = ['citrus' => ['pineapple'], 'berries' => [1 => 'blueberry'], 'k' => ['now' => 'array'], 9 => 'scalar'];
show('replaced', array_replace_recursive($base, $replacements));
show('chain', array_replace_recursive(['a' => ['b' => 1, 'c' => 2]], ['a' => ['b' => 10]], ['a' => ['d' => 4]]));
show('only base', array_replace_recursive([2 => 'x']));
$gap = [5 => 'a', 6 => 'b'];
unset($gap[6]);
$re = array_replace_recursive($gap, [5 => ['z']]);
$re[] = 'next';
show('next key kept', array_keys($re));
$ref = ['deep' => 1];
$holder = ['r' => &$ref];
$out = array_replace_recursive($holder, ['r' => ['deep' => 2, 'more' => 3]]);
show('reference separated', [$out, $ref]);
try { array_replace_recursive([1], 'x'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
