<?php
// Truffle PHP only (B1 declares no Serializable class): a nested unserialize() an unserialize_callback_func makes
// while a Serializable::unserialize() reads (level 2, locked: the data is its own) returns the value its delayed
// __unserialize() assigned through the root reference; a shared Serializable object is numbered, and its
// serialize() calling serialize($this) refers back to it.
// (An unshared one, [new Again()], isn't numbered in php-src; Truffle PHP's host can't tell, so it isn't here.)

echo "-- a shared Serializable object met again from its own serialize()\n";
class Again implements Serializable {
    public $depth = 0;
    public function serialize() {
        if ($this->depth++ > 0) return 'deep';
        return serialize($this);
    }
    public function unserialize($data) { echo "unserialize($data)\n"; }
}
$a = new Again();
echo serialize([$a, $a]), "\n";

echo "-- a nested unserialize() from unserialize_callback_func\n";
class Assigner {
    public function __unserialize(array $data) {
        echo "[__unserialize]";
        $data[0] = 'assigned by __unserialize';
    }
}
class Outer implements Serializable {
    public $inner;
    public function serialize() { return ''; }
    public function unserialize($data) {
        $this->inner = unserialize('O:7:"Unknown":0:{}');
    }
}
function loader($class) {
    echo "[loader $class]";
    var_dump(unserialize('a:1:{i:0;O:8:"Assigner":1:{i:0;R:1;}}'));
}
ini_set('unserialize_callback_func', 'loader');
$outer = unserialize('C:5:"Outer":0:{}');
echo get_class($outer), ' ', get_class($outer->inner), "\n";
var_dump(unserialize('a:1:{i:0;O:8:"Assigner":1:{i:0;R:1;}}'));
echo "done\n";
