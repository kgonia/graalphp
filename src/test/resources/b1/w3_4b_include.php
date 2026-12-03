<?php
// include/require share the including scope: a function's variables, a method's $this and class
function run() {
    $local = 'original';
    $r = include __DIR__ . '/w3_4b_include/vars.php';
    var_dump($r, $local, $fromFile);
    var_dump(isset($GLOBALS['fromFile']));
}
run();

class Widget {
    const KIND = 'widget';
    public $name = 'w1';
    public function describe() { return require __DIR__ . '/w3_4b_include/method.php'; }
}
class Gadget extends Widget { public $name = 'g1'; }
echo (new Widget())->describe(), "\n";
echo (new Gadget())->describe(), "\n";

// at the top level an included file's variables are globals
$local = 'top';
$r = include __DIR__ . '/w3_4b_include/vars.php';
var_dump($r, $local, $fromFile);

// *_once: a second inclusion returns true without running the file
var_dump(include_once __DIR__ . '/w3_4b_include/once.php');
var_dump(include_once __DIR__ . '/w3_4b_include/once.php');
var_dump(require_once __DIR__ . '/w3_4b_include/once.php');
echo from_once(), "\n";

// a file that falls off its end returns 1
var_dump(include __DIR__ . '/w3_4b_include/plain.php');

// nested includes inside a function share that function's scope
function nest() {
    $depth = 0;
    $r = include __DIR__ . '/w3_4b_include/nested.php';
    return "$r $depth";
}
echo nest(), "\n";

// a missing file: include warns and returns false
function missing() {
    $r = include __DIR__ . '/w3_4b_include/does-not-exist.php';
    var_dump($r);
    $r = @include 'also-missing.php';
    var_dump($r);
}
missing();
// require of a missing file throws
try {
    require __DIR__ . '/w3_4b_include/nope.php';
} catch (Error $e) {
    echo get_class($e), ': ', $e->getMessage(), "\n";
}
echo "end\n";
