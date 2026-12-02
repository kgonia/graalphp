<?php
// serialize() / unserialize() of scalars, strings, arrays and references (W3-3b, SerializeCore)
function show($label, $value) {
    $s = serialize($value);
    echo $label, ": ", $s, "\n";
    $back = unserialize($s);
    echo "  round trip: ", $back === $value ? "identical" : "differs", "\n";
}

show("null", null);
show("true", true);
show("false", false);
show("zero", 0);
show("negative", -42);
show("max", PHP_INT_MAX);
show("min", PHP_INT_MIN);
show("empty string", "");
show("binary", "a\0b\"quoted\";");
$bytes = "\xff\xfe\x00\x80 high";
echo "high bytes: ", bin2hex(serialize($bytes)), " ", unserialize(serialize($bytes)) === $bytes ? "identical" : "differs", "\n";
show("utf8", "zażółć gęślą jaźń");
show("list", [1, 2, 3]);
show("hash", ['a' => 1, 'b' => [true, null, 'x' => 'y'], 10 => 'ten', '11' => 'eleven', '011' => 'not int']);
show("nested", [[[[]]], ['k' => ['k' => ['k' => 'deep']]]]);
show("negative keys", [-5 => 'a', -1 => 'b', PHP_INT_MAX => 'c']);

// floats with serialize_precision -1 (the shortest round trip) and with a precision
$floats = [0.1, 1.0, -0.0, 0.1 + 0.2, 1e22, 1.5e-7, 123456789.125, -1.7976931348623157e308, 5e-324, INF, -INF];
echo serialize($floats), "\n";
$nan = unserialize(serialize(NAN));
var_dump(is_nan($nan), serialize(NAN));
foreach (['17', '5', '1', '0'] as $precision) {
    ini_set('serialize_precision', $precision);
    echo "precision ", ini_get('serialize_precision'), ": ", serialize([0.1, 1 / 3, 123456789.0, 0.0, -2.5, 1e-10, INF]), "\n";
}
var_dump(ini_set('serialize_precision', '-2'));
var_dump(ini_set('serialize_precision', '-1'));
var_dump(ini_get('serialize_precision'));

// unserialize() of floats in every form the scanner takes
foreach (['d:1;', 'd:-1.5;', 'd:.5;', 'd:5.;', 'd:1e3;', 'd:1.5E-3;', 'd:+2;', 'd:INF;', 'd:-INF;', 'd:1e;'] as $data) {
    var_dump(unserialize($data));
}
// integers: signs, leading zeros, the range
foreach (['i:+7;', 'i:-0;', 'i:007;', 'i:9223372036854775807;', 'i:-9223372036854775808;'] as $data) {
    var_dump(unserialize($data));
}
var_dump(unserialize('i:9223372036854775808;'));
var_dump(unserialize('i:-99999999999999999999;'));

// references: R: keeps the aliases, r: the same object
$x = 'shared';
$refs = ['p' => &$x, 'q' => &$x, 'r' => 'plain', 's' => [&$x]];
echo $s = serialize($refs), "\n";
$u = unserialize($s);
$u['p'] = 'changed';
var_dump($u);
$first = 1;
$list = [&$first, 2, &$first];
unset($first);
echo $s = serialize($list), "\n";
$u = unserialize($s);
$u[0] = 'via 0';
var_dump($u);
$self = ['me' => &$self];
echo serialize($self), "\n";
// a reference only one element holds is a value
$tmp = 1;
$single = [&$tmp];
unset($tmp);
echo serialize($single), "\n";
// unserialize() of references the data makes
$u = unserialize('a:3:{i:0;s:1:"a";i:1;R:2;i:2;a:1:{i:0;R:2;}}');
$u[1] = 'b';
var_dump($u);
$u = unserialize('a:2:{s:1:"k";i:1;s:1:"k";R:2;}');
var_dump($u);
$u = unserialize('a:2:{i:5;i:1;s:1:"5";i:2;}');
var_dump($u);
// the whole value a reference: the result is its value
$u = unserialize('a:1:{i:0;R:1;}');
echo gettype($u), " ", count($u), "\n";

echo "done\n";
