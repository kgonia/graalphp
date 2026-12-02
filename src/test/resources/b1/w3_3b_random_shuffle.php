<?php
// The default engine's draws in shuffle(), str_shuffle() and array_rand() after a seed (php_random_range), and
// uniqid()'s format.

function show($label, $value) { echo $label, ': ', json_encode($value), "\n"; }

echo "-- shuffle\n";
mt_srand(42);
$a = range(1, 10);
var_dump(shuffle($a));
show('list', $a);
shuffle($a);
show('again', $a);
mt_srand(42);
$h = ['x' => 'a', 'y' => 'b', 3 => 'c', 'z' => 'd', 10 => 'e'];
shuffle($h);
show('hash becomes a list', $h);
$h[] = 'f';
show('next key', array_keys($h));
mt_srand(5);
$x = 1;
$r = [&$x, 2, 3, 4];
shuffle($r);
$x = 99;
show('reference kept', $r);
$e = [];
var_dump(shuffle($e), $e);
mt_srand(4);
$gaps = [1, 2, 3, 4, 5, 6];
unset($gaps[1], $gaps[4]);
shuffle($gaps);
show('after unset', $gaps);
mt_srand(9);
$orig = ["a", "b", "c", "d", "e", "f", "g", "h"];
$copy = $orig;
shuffle($copy);
show('copy', $copy);
show('original', $orig);
$p = [10, 20, 30];
next($p);
next($p);
mt_srand(1);
shuffle($p);
show('pointer reset', current($p));
$one = ['k' => 'only'];
shuffle($one);
show('one', $one);
mt_srand(42, 1);
$l = range(1, 10);
shuffle($l);
show('MT_RAND_PHP', $l);
$s = 'string';
try { shuffle($s); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }

echo "-- str_shuffle\n";
mt_srand(42);
show('abc', str_shuffle('abcdefghij'));
show('again', str_shuffle('abcdefghij'));
var_dump(str_shuffle(''), str_shuffle('a'));
mt_srand(7);
echo bin2hex(str_shuffle("\x00\xff\x80ab\x00")), "\n";
mt_srand(3);
$long = str_repeat('0123456789', 30);
$shuffled = str_shuffle($long);
$c1 = str_split($shuffled);
sort($c1);
$c2 = str_split($long);
sort($c2);
var_dump(strlen($shuffled), $c1 === $c2, substr($shuffled, 0, 40));
mt_srand(8);
show('int', str_shuffle(12345));

echo "-- array_rand\n";
mt_srand(42);
show('one of a hash', array_rand(['a' => 1, 'b' => 2, 'c' => 3, 'd' => 4]));
show('three of ten', array_rand(range(0, 9), 3));
show('eight of ten', array_rand(range(0, 9), 8));
show('all of five', array_rand(['p' => 1, 'q' => 2, 'r' => 3, 's' => 4, 't' => 5], 5));
show('after all', mt_rand());
mt_srand(2);
$picks = [];
for ($i = 0; $i < 12; $i++) $picks[] = array_rand(range(0, 99));
show('picks', $picks);
mt_srand(2);
$mixed = ['first' => 1, 7 => 2, 'third' => 3, 8 => 4, 'fifth' => 5, 9 => 6];
show('half', array_rand($mixed, 3));
show('two', array_rand($mixed, 2));
show('four', array_rand($mixed, 4));
mt_srand(2, 1);
show('MT_RAND_PHP', array_rand(range(0, 999), 5));
show('single', array_rand([5 => 'x']));
foreach ([0, -1, 4] as $num) {
    try { array_rand([1, 2, 3], $num); } catch (ValueError $e) { echo 'ValueError: ', $e->getMessage(), "\n"; }
}
try { array_rand([]); } catch (ValueError $e) { echo 'ValueError: ', $e->getMessage(), "\n"; }
try { array_rand([], 5); } catch (ValueError $e) { echo 'ValueError: ', $e->getMessage(), "\n"; }
try { array_rand('abc'); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }

echo "-- uniqid\n";
$u = uniqid();
$v = uniqid();
var_dump(strlen($u), preg_match('/^[0-9a-f]{13}$/', $u), $u !== $v, strcmp($u, $v) < 0);
$w = uniqid('wp_', true);
var_dump(strlen($w), preg_match('/^wp_[0-9a-f]{13}\d\.\d{8}$/', $w));
var_dump(strlen(uniqid('', true)), str_starts_with(uniqid("a\0b"), "a\0b"), strlen(uniqid(42)));
try { uniqid([]); } catch (TypeError $e) { echo 'TypeError: ', $e->getMessage(), "\n"; }
