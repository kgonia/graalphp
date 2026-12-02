<?php
// W3-3b files: resources as PHP values (ids, types, conversions, comparisons, array offsets, dumps, the closed
// state) and the closing of a stream when its last reference goes.
$home = getcwd();
$dir = tempnam(sys_get_temp_dir(), 'w3b');
unlink($dir);
mkdir($dir);
chdir($dir);

echo "--- ids: the default context is made by the first function that takes one\n";
$m = fopen('php://memory', 'w+');
$c = stream_context_create();
$t = fopen('php://temp', 'r+');
var_dump($m, $c, $t, stream_context_get_default(), get_resource_id($m), get_resource_id($c));
var_dump(file_put_contents('id.txt', 'x'), get_resource_id(fopen('php://memory', 'r')));
var_dump(file_get_contents('id.txt'), scandir('.') !== false, get_resource_id(fopen('php://memory', 'r')));

echo "--- types and conversions\n";
var_dump(gettype($m), get_debug_type($m), get_debug_type($c), get_resource_type($m), get_resource_type($c));
var_dump((int)$m, (float)$m, (bool)$m, (string)$m, intval($m), floatval($m), strval($m), boolval($m));
var_dump(is_resource($m), is_scalar($m), is_object($m), is_numeric($m), is_string($m), is_int($m), is_null($m));
echo $m, " ", $c, "\n";
echo "concat: " . $m . "\n";
print_r($m);
echo "\n";
print_r([$m, 'k' => $c]);
var_export($m);
echo "\n";
var_export([1 => $m]);
echo "\n";
var_dump([$m, [$c]]);
var_dump(json_encode($m), json_last_error_msg(), json_encode([$m]), json_last_error());
var_dump((array)$m);

echo "--- comparisons\n";
var_dump($m == $m, $m === $m, $m == $t, $m === $t, $m != $t, $m < $t, $t > $m, $m <= $m, $t >= $m, max($m, $t) === $t, min($m, $t) === $m);
var_dump($m == 5, $m == 5.0, $m == '5', $m == '5abc', $m == 'Resource id #5', $m == true, $m == false, $m == null);
var_dump($m > 4, $m < 6, null < $m, [] > $m, $m == [5]);
$copy = $m;
var_dump($copy === $m, in_array($m, [1, $t, $m], true), array_search($t, [$m, $t]));

echo "--- array offsets\n";
$a = [];
$a[$m] = 'by resource';
$a[$t] = 'temp';
var_dump($a, $a[$m], isset($a[$m]), array_key_exists(5, $a));
unset($a[$m]);
var_dump($a);

echo "--- arithmetic\n";
try { var_dump($m + 1); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { var_dump($m * 2); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { var_dump(strlen($m)); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { var_dump(str_repeat('x', $m)); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }

echo "--- closing\n";
$copy = $m;
var_dump(fclose($m), $m, $copy, gettype($copy), get_debug_type($copy), get_resource_type($copy), is_resource($copy));
var_dump((int)$copy, (string)$copy, (bool)$copy, $copy == $m, get_resource_id($copy));
try { fclose($copy); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { fwrite($copy, 'x'); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { fread($c, 1); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { fread('x', 1); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { feof(null); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
try { get_resource_type(5); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
var_dump(is_resource(5), is_resource(null));
$d = opendir('.');
var_dump(fclose($d), is_resource($d));
try { readdir($t); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
closedir($d);
try { closedir($d); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
fclose($t);

echo "--- the last reference closes the stream\n";
function lockIt() {
    $f = fopen('lock.txt', 'c');
    var_dump(flock($f, LOCK_EX));
}
lockIt();
$g = fopen('lock.txt', 'c');
var_dump(flock($g, LOCK_EX | LOCK_NB));
$k = fopen('lock.txt', 'c');
var_dump(flock($k, LOCK_EX | LOCK_NB, $wb), $wb);
$alias = $g;
unset($g);
var_dump(flock($k, LOCK_EX | LOCK_NB), get_resource_type($alias));
$alias = null;
var_dump(flock($k, LOCK_EX | LOCK_NB, $wb), $wb);
$holder = ['stream' => $k];
$k = 'replaced';
$other = fopen('lock.txt', 'c');
var_dump(flock($other, LOCK_SH | LOCK_NB));
$holder = [];
var_dump(flock($other, LOCK_SH | LOCK_NB));
fclose($other);
function opened() { return fopen('php://memory', 'r+'); }
var_dump(get_resource_type(opened()));
$kept = opened();
fwrite($kept, 'kept');
rewind($kept);
var_dump(fread($kept, 10));
fclose($kept);

unlink('lock.txt');
unlink('id.txt');
chdir($home);
var_dump(rmdir($dir));
