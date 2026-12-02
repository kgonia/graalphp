<?php
// unserialize() of classes that aren't there (__PHP_Incomplete_Class) and its options (W3-3b, SerializeCore).
// Every object stays alive until the end, so var_dump's object ids are the same on every runtime.
class Known {
    public $v = 1;
    protected $w = 2;
}
class Named {
    public function __toString() { return 'Known'; }
}
function typeError($options) {
    try {
        unserialize('i:1;', $options);
        echo "no error\n";
    } catch (TypeError $ex) {
        echo "TypeError: ", $ex->getMessage(), "\n";
    }
}
function valueError($options) {
    try {
        unserialize('i:1;', $options);
        echo "no error\n";
    } catch (ValueError $ex) {
        echo "ValueError: ", $ex->getMessage(), "\n";
    }
}

$a = unserialize('O:7:"Missing":3:{s:1:"a";i:1;s:4:"' . "\0*\0b" . '";s:1:"x";s:4:"list";a:1:{i:0;O:5:"Other":0:{}}}');
var_dump($a);
var_dump(is_object($a), $a instanceof __PHP_Incomplete_Class, gettype($a));
echo serialize($a), "\n";
var_export($a);
echo "\n", json_encode($a), "\n";
$b = unserialize('C:7:"Missing":3:{abc}');
var_dump($b);
echo serialize($b), "\n";
$c = unserialize('a:2:{i:0;O:6:"Absent":0:{}i:1;r:2;}');
var_dump($c[0] === $c[1]);
echo serialize($c), "\n";

echo "-- allowed_classes\n";
$k = new Known();
$known = serialize($k);
$d = unserialize($known, ['allowed_classes' => false]);
var_dump($d);
echo serialize($d), "\n";
$pair = [new Known(), new stdClass()];
$e = unserialize(serialize($pair), ['allowed_classes' => ['stdClass']]);
var_dump($e);
$f = unserialize($known, ['allowed_classes' => true]);
var_export($f);
echo "\n";
$g = unserialize($known, ['allowed_classes' => ['KNOWN', 'Other']]);
var_export($g);
echo "\n";
$named = new Named();
$h = unserialize($known, ['allowed_classes' => [$named]]);
var_export($h);
echo "\n";
$i = unserialize($known, ['allowed_classes' => []]);
var_export($i);
echo "\n";
$j = unserialize('O:7:"Missing":0:{}', ['allowed_classes' => ['Missing']]);
var_export($j);
echo "\n";
var_dump(unserialize('O:3:"a b":0:{}', ['allowed_classes' => false]));
var_dump(unserialize('O:3:"a b":0:{}'));

echo "-- max_depth\n";
var_dump(unserialize('a:1:{i:0;a:1:{i:0;a:0:{}}}', ['max_depth' => 2]));
var_dump(unserialize('a:1:{i:0;a:1:{i:0;a:1:{i:0;i:1;}}}', ['max_depth' => 2]));
var_dump(unserialize('a:1:{i:0;a:1:{i:0;i:1;}}', ['max_depth' => 0]));
var_dump(ini_get('unserialize_max_depth'));
ini_set('unserialize_max_depth', '1');
var_dump(unserialize('a:1:{i:0;a:1:{i:0;i:1;}}'));
var_dump(unserialize('a:1:{i:0;a:1:{i:0;i:1;}}', ['max_depth' => 5]));
ini_set('unserialize_max_depth', '4096');

echo "-- option errors\n";
typeError(['allowed_classes' => 1]);
typeError(['allowed_classes' => null]);
typeError(['allowed_classes' => [1]]);
typeError(['allowed_classes' => [true]]);
valueError(['allowed_classes' => ['not a name']]);
valueError(['allowed_classes' => ["Nul\0Name"]]);
typeError(['max_depth' => '3']);
valueError(['max_depth' => -1]);
typeError('options');
var_dump(unserialize('i:1;', ['unknown' => 1]));
echo "done\n";
