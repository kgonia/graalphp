<?php
// serialize() / unserialize() of objects: visibilities, magic methods, back-references (W3-3b, SerializeCore)
class Point {
    public $x = 1;
    protected $y = 2;
    private $z = 3;
    public int $typed = 4;
    public ?array $tags = null;
    public function sum() { return $this->x + $this->y + $this->z; }
}
class Sleeper {
    public $keep = 'k';
    protected $prot = 'p';
    private $priv = 'v';
    public $drop = 'd';
    public $names;
    public function __sleep() { echo "  __sleep\n"; return $this->names; }
    public function __wakeup() { echo "  __wakeup keep=", $this->keep, "\n"; }
}
class Magic {
    public $data;
    public function __construct($data) { $this->data = $data; }
    public function __serialize() { echo "  __serialize\n"; return ['payload' => $this->data, 'when' => 'now']; }
    public function __unserialize($array) { echo "  __unserialize ", json_encode($array), "\n"; $this->data = $array['payload']; }
}
class Node {
    public $name;
    public $next;
    public function __construct($name) { $this->name = $name; }
}

$p = new Point();
$p->x = 10;
echo $s = serialize($p), "\n";
$q = unserialize($s);
var_export($q);
echo "\nsum ", $q->sum(), "\n";

echo "-- __sleep\n";
$sleeper = new Sleeper();
$sleeper->names = ['keep', 'priv', 'prot'];
echo $s = serialize($sleeper), "\n";
var_export(unserialize($s));
echo "\n";
$sleeper->names = ['keep', 'missing', 'keep', 7];
echo $s = serialize($sleeper), "\n";
$sleeper->names = 'not an array';
echo $s = serialize([$sleeper, 'after']), "\n";
$sleeper->names = [['nested']];
echo $s = serialize($sleeper), "\n";

echo "-- __serialize / __unserialize\n";
$magic = new Magic(['list' => [1, 2], 'inner' => new Magic('leaf')]);
echo $s = serialize($magic), "\n";
$back = unserialize($s);
var_export($back);
echo "\n";
echo $s = serialize([new Magic(1), new Magic(2)]), "\n";
$both = unserialize($s);
echo count($both), "\n";

echo "-- back-references\n";
$a = new Node('a');
$b = new Node('b');
$a->next = $b;
$b->next = $a;
$graph = [$a, $b, 'again' => $a];
echo $s = serialize($graph), "\n";
$g = unserialize($s);
echo $g[0]->next === $g[1] ? "a->b ok\n" : "a->b broken\n";
echo $g[1]->next === $g[0] ? "b->a ok\n" : "b->a broken\n";
echo $g['again'] === $g[0] ? "again ok\n" : "again broken\n";
$g[0]->next = null;
$g[1]->next = null;
$obj = new Node('ref');
$holder = ['o' => &$obj, 'p' => &$obj, 'plain' => $obj];
echo $s = serialize($holder), "\n";
$h = unserialize($s);
$h['o'] = 'replaced';
var_dump($h['p'], $h['plain'] instanceof Node);
$self = new stdClass();
$self->me = $self;
$self->list = [$self];
echo $s = serialize($self), "\n";
$back = unserialize($s);
echo $back->me === $back && $back->list[0] === $back ? "self ok\n" : "self broken\n";
$back->me = null;
$back->list = null;

echo "-- property names the data spells differently\n";
var_export(unserialize('O:5:"Point":3:{s:4:"' . "\0*\0x" . '";i:100;s:1:"y";i:200;s:8:"' . "\0Point\0z" . '";i:300;}'));
echo "\n";
var_export(unserialize('O:5:"Point":1:{s:8:"' . "\0point\0z" . '";i:9;}'));
echo "\n";
var_dump(unserialize('O:5:"Point":1:{s:2:"' . "\0x" . '";i:1;}'));
var_dump(unserialize('O:5:"Point":1:{s:3:"' . "\0xy" . '";i:1;}'));
var_export(unserialize('O:8:"stdClass":2:{i:5;s:3:"int";s:1:"a";a:0:{}}'));
echo "\n";

echo "-- typed properties\n";
var_export(unserialize('O:5:"Point":2:{s:5:"typed";i:42;s:4:"tags";a:1:{i:0;s:1:"t";}}'));
echo "\n";
foreach (['s:1:"7";', 'd:7.5;', 'N;', 'b:1;', 'a:0:{}'] as $value) {
    try {
        unserialize('O:5:"Point":1:{s:5:"typed";' . $value . '}');
        echo "no error\n";
    } catch (TypeError $e) {
        echo "TypeError: ", $e->getMessage(), "\n";
    }
}
try {
    unserialize('O:5:"Point":1:{s:4:"tags";s:1:"x";}');
} catch (TypeError $e) {
    echo "TypeError: ", $e->getMessage(), "\n";
}
echo "done\n";
