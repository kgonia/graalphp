<?php
class Noisy {
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function __destruct() { echo "destruct ", $this->name, "\n"; }
}
class Waker {
    public $name;
    public function __wakeup() { echo "wakeup ", $this->name, "\n"; if ($this->name === 'bad') throw new Exception("wakeup failed"); }
    public function __destruct() { echo "destruct waker ", $this->name, "\n"; }
}
class Unser {
    public $name;
    public function __unserialize($data) { echo "unserialize ", $data['name'], "\n"; $this->name = $data['name']; if ($data['name'] === 'bad') throw new Exception("unserialize failed"); }
    public function __destruct() { echo "destruct unser ", $this->name, "\n"; }
}
class Plain {
    public $x;
}
class Sleepy {
    public $a;
    public function __sleep() { echo "sleep\n"; return ['a']; }
}
class Holder {
    public function __serialize() { echo "serialize\n"; return ['fresh' => new Noisy('fresh')]; }
}
function attempt($data) {
    try {
        $r = unserialize($data);
        echo "result ", gettype($r), "\n";
        $r = null;
        echo "freed\n";
    } catch (Exception $e) {
        echo "Exception: ", $e->getMessage(), "\n";
    }
}
attempt('a:2:{i:0;O:5:"Noisy":1:{s:4:"name";s:2:"n1";}i:1;i:x;}');
attempt('a:3:{i:0;O:5:"Waker":1:{s:4:"name";s:2:"w1";}i:1;O:5:"Noisy":1:{s:4:"name";s:2:"n2";}i:2;i:x;}');
attempt('O:5:"Waker":2:{s:4:"name";s:2:"w2";s:4:"name";i:x;}');
attempt('a:2:{i:0;O:5:"Unser":1:{s:4:"name";s:2:"u1";}i:1;i:x;}');
attempt('O:5:"Unser":2:{s:4:"name";s:2:"u2";s:1:"y";i:x;}');
attempt('a:3:{i:0;O:5:"Waker":1:{s:4:"name";s:3:"bad";}i:1;O:5:"Waker":1:{s:4:"name";s:5:"later";}i:2;O:5:"Noisy":1:{s:4:"name";s:2:"n3";}}');
attempt('a:3:{i:0;O:5:"Unser":1:{s:4:"name";s:2:"ok";}i:1;O:5:"Unser":1:{s:4:"name";s:3:"bad";}i:2;O:5:"Unser":1:{s:4:"name";s:5:"later";}}');
attempt('a:2:{i:0;O:5:"Noisy":1:{s:4:"name";s:2:"n4";}i:1;O:7:"Closure":0:{}}');
attempt('a:2:{i:0;O:5:"Noisy":1:{s:4:"name";s:2:"n5";}i:0;O:5:"Noisy":1:{s:4:"name";s:2:"n6";}}');
attempt('O:5:"Plain":1:{s:1:"y";i:1;}');
echo serialize(new Holder()), "\n";
echo "after holder\n";
$n = new Noisy('kept');
$s = new Sleepy();
$s->a = $n;
echo serialize([$s, $n]), "\n";
$n = null;
$s = null;
echo "end\n";
