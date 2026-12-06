<?php
class Base0 {
    private $x = 'base-x';
    protected $p = 'base-p';
    public $pub = 'base-pub';
    function baseX() { return $this->x; }
    function setBaseX($v) { $this->x = $v; }
    function vars() { return get_object_vars($this); }
}
class Child0 extends Base0 {
    private $x = 'child-x';
    public $own = 1;
    function childX() { return $this->x; }
    function childVars() { return get_object_vars($this); }
}
$c = new Child0;
$c->setBaseX('changed');
echo $c->baseX(), " ", $c->childX(), "\n";
var_dump($c);
var_dump((array) $c);
echo str_replace("\0", '\0', serialize($c)), "\n";
print_r(get_object_vars($c));
print_r($c->vars());
print_r($c->childVars());
$u = unserialize(serialize($c));
echo $u->baseX(), " ", $u->childX(), "\n";
foreach ((array) $c as $k => $v) echo strlen($k), ":", str_replace("\0", '|', $k), " ";
echo "\n";
// dynamic property names
$name = 'dyn';
$o = new stdClass;
$o->$name = 1;
$o->{'a b'} = 2;
$o->$name += 5;
$o->{$name . '2'} = [1];
$o->{$name . '2'}[] = 2;
var_dump(isset($o->$name), isset($o->nope), empty($o->{'a b'}));
unset($o->$name);
var_dump($o);
$prop = 'own';
$c->$prop = 7;
echo $c->$prop, "\n";
$priv = 'x';
try { echo $c->$priv; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { $c->$priv = 1; } catch (Error $e) { echo $e->getMessage(), "\n"; }
$prot = 'p';
try { echo $c->$prot; } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(isset($c->$priv), isset($c->$prot), isset($c->pub));
// (object) casts
var_dump((object) ['a' => 1, 'b' => [2], 5 => 'five']);
var_dump((object) null, (object) 'str', (object) 1.5, (object) true);
$same = new Child0;
var_dump((object) $same === $same);
$arr = (array) (object) ['k' => 'v', 7 => 'seven'];
var_dump($arr);
$obj = (object) ['x' => 1];
$obj->y = 2;
var_dump((array) $obj);
// comparison
$a1 = new Child0; $a2 = new Child0;
var_dump($a1 == $a2, $a1 != $a2, $a1 === $a2);
$a2->own = 2;
var_dump($a1 == $a2, $a1 < $a2);
var_dump(new stdClass == new stdClass, new stdClass == new Child0);
