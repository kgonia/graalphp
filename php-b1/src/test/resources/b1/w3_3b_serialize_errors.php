<?php
// serialize() / unserialize() failures: corrupt input, refused classes, exceptions from magic methods, nested
// calls and unserialize_callback_func (W3-3b, SerializeCore). The destructor order around failures is
// W3ExtensionsTest's.
class Waker {
    public $name;
    public function __wakeup() {
        echo "  __wakeup ", $this->name, "\n";
        if ($this->name === 'bad') throw new Exception("wakeup failed");
    }
}
class Unser {
    public $name;
    public function __unserialize($data) {
        echo "  __unserialize ", $data['name'], "\n";
        $this->name = $data['name'];
        if ($data['name'] === 'bad') throw new Exception("unserialize failed");
    }
}
class BadSleep {
    public function __sleep() { throw new Exception("sleep failed"); }
}
class BadSerialize {
    public function __serialize() { return 'not an array'; }
}
class ThrowSerialize {
    public function __serialize() { throw new Exception("serialize failed"); }
}
class Outer {
    public $inner;
    public function __serialize() { return ['nested' => serialize([$this->inner, $this->inner])]; }
    public function __unserialize($data) { $this->inner = unserialize($data['nested']); }
}
class Leaf {
    public $v = 'leaf';
}
function gen() { yield 1; }
function loader($class) { echo "  loader(", $class, ")\n"; }
function attempt($data) {
    try {
        var_export(unserialize($data));
        echo "\n";
    } catch (Exception $e) {
        echo "Exception: ", $e->getMessage(), "\n";
    }
}
function serializeAttempt($value) {
    try {
        echo serialize($value), "\n";
    } catch (Exception $e) {
        echo "Exception: ", $e->getMessage(), "\n";
    }
}

echo "-- corrupt data\n";
$corrupt = ['x', 'i:1', 'i:1;junk', 's:3:"ab";', 's:5:"abc";', 'a:1:{i:0;i:1;', 'a:1:{i:0;i:1;}}', 'N;N;', 'N', 'b:2;', 'b:1',
    'd:x;', 'r:1;', 'R:1;', 'R:0;', 'a:1:{i:0;r:1;}', 'a:1:{i:0;r:5;}', 'a:-1:{}', 'a:1:{s:1:"a";}', 'a:2:{i:0;i:1;i:1;i:2;',
    'a:1:{N;i:1;}', 'a:1:{a:0:{}i:1;}', 'a:1:{d:1.5;i:1;}', 'a:1:{O:8:"stdClass":0:{}i:1;}', 'a:1:{i:0;}',
    'O:8:"stdClass"', 'O:8:"stdClass":', 'O:8:"stdClass":1', 'O:8:"stdClass":1:{s:1:"a";', 'O:8:"stdClass":-1:{}',
    'O:8:"stdClass":1:{N;i:1;}', 'O:0:"":0:{}', 'O:1:"\\":0:{}', 'O:4:"a\\b":0:{}', 'O:9:"stdClass":0:{}',
    'C:8:"stdClass":5:{abc}', 'C:8:"stdClass":-1:{}', 'C:8:"stdClass":2:{ab', 'C:8:"stdClass":1:{ab}', 'C:4:"Leaf":0:{}',
    'E:3:"Foo";', 'E:11:"Missing:Foo";', 'E:8:"Leaf:Foo";', 'E:6:"1A:Foo";', 'S:3:"\\61bc";', 'S:2:"\\zz";',
    'i:1;' . "\0", 'a:0:{}', 'a:0:{}}'];
foreach ($corrupt as $data) {
    echo json_encode($data), " => ";
    attempt($data);
}
var_dump(unserialize(''));

echo "-- refused classes\n";
serializeAttempt(function () {});
serializeAttempt(['list' => [gen()]]);
attempt('O:7:"Closure":0:{}');
attempt('C:7:"Closure":0:{}');
attempt('O:9:"Generator":0:{}');
attempt('a:2:{i:0;O:4:"Leaf":0:{}i:1;O:7:"Closure":0:{}}');

echo "-- exceptions from magic methods\n";
$leaf = new Leaf();
serializeAttempt([$leaf, new BadSleep(), $leaf]);
serializeAttempt(new ThrowSerialize());
try {
    serialize([new BadSerialize()]);
} catch (TypeError $e) {
    echo "TypeError: ", $e->getMessage(), "\n";
}

echo "-- delayed calls\n";
attempt('a:2:{i:0;O:5:"Waker":1:{s:4:"name";s:2:"w1";}i:1;i:x;}');
attempt('O:5:"Waker":2:{s:4:"name";s:2:"w2";s:4:"name";i:x;}');
attempt('a:2:{i:0;O:5:"Unser":1:{s:4:"name";s:2:"u1";}i:1;i:x;}');
attempt('a:3:{i:0;O:5:"Waker":1:{s:4:"name";s:3:"bad";}i:1;O:5:"Waker":1:{s:4:"name";s:5:"later";}i:2;i:3;}');
attempt('a:3:{i:0;O:5:"Unser":1:{s:4:"name";s:2:"ok";}i:1;O:5:"Unser":1:{s:4:"name";s:3:"bad";}i:2;O:5:"Unser":1:{s:4:"name";s:5:"later";}}');
attempt('a:2:{i:0;O:5:"Waker":1:{s:4:"name";s:2:"w3";}i:1;O:7:"Closure":0:{}}');
attempt('a:2:{i:0;O:5:"Waker":1:{s:4:"name";s:2:"w4";}i:1;O:5:"Unser":1:{s:4:"name";s:2:"u4";}}');

echo "-- nested calls\n";
$outer = new Outer();
$outer->inner = new Leaf();
echo $s = serialize($outer), "\n";
$copy = unserialize($s);
var_dump($copy->inner[0] === $copy->inner[1]);

echo "-- unserialize_callback_func\n";
ini_set('unserialize_callback_func', 'loader');
attempt('O:4:"Late":0:{}');
attempt('O:4:"Leaf":0:{}');
ini_set('unserialize_callback_func', 'nope');
try {
    unserialize('O:4:"Late":0:{}');
} catch (Error $e) {
    echo "Error: ", $e->getMessage(), "\n";
}
ini_set('unserialize_callback_func', '');
attempt('O:4:"Late":0:{}');
echo "done\n";
