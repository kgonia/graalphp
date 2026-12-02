<?php
$o = unserialize('O:7:"Missing":1:{s:1:"a";i:1;}');
try {
    $o->a = 2;
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
try {
    $o->b[] = 2;
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
try {
    $o->run();
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
$p = unserialize('O:7:"Missing":0:{}', ['allowed_classes' => false]);
var_dump($p);
echo serialize([$o, $p]), "\n";
var_dump(property_exists($o, 'a'));
var_dump(property_exists($o, '__PHP_Incomplete_Class_Name'));
var_dump(property_exists('__PHP_Incomplete_Class', 'a'));
function argument() {
    echo "argument evaluated\n";
    return 1;
}
try {
    $o->__construct(argument());
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
