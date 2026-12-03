<?php
class Bag {
    private $data = ['a' => 1];
    public $real = 'r';
    public function __get($n) { echo "get $n\n"; return $this->data[$n] ?? null; }
    public function __set($n, $v) { echo "set $n\n"; $this->data[$n] = $v; }
    public function __isset($n) { echo "isset $n\n"; return isset($this->data[$n]); }
    public function __unset($n) { echo "unset $n\n"; unset($this->data[$n]); }
    public function __call($m, $args) { return "$m(" . implode(",", $args) . ")"; }
    public static function __callStatic($m, $args) { return "static $m(" . count($args) . ")"; }
    public function __invoke($x) { return $x * 2; }
}
$b = new Bag;
echo $b->a, "\n";
$b->b = 5;
echo $b->b, "\n";
var_dump(isset($b->a), isset($b->zz), empty($b->a), $b->zz ?? "dflt");
$b->a += 10;
echo $b->a, "\n";
$b->a++;
echo $b->a, "\n";
$b->c .= "x";
unset($b->a);
var_dump(isset($b->a));
echo $b->real, "\n";
unset($b->real);
echo $b->real ?? "gone", "\n";
$b->real = 'back';
echo $b->real, "\n";
echo $b->doIt(1, 2), "\n";
echo Bag::stat(1, 2, 3), "\n";
echo $b(21), "\n";
var_dump(is_callable($b), is_callable([$b, 'anything']));
echo implode(",", array_map($b, [1, 2])), "\n";
$name = 'dyn';
$b->$name = 7;
echo $b->$name, "\n";
var_dump(isset($b->$name));
unset($b->$name);
$b->arr = [1];
$b->arr[] = 2;
var_dump($b->arr);
// recursion guard: __get reading the same property inside falls back to the real one
class G { public function __get($n) { echo "G get $n\n"; return $this->$n; } }
$g = new G;
var_dump($g->missing);
class S { private $hidden = 'h'; public function __get($n) { return "magic $n"; } }
$s = new S;
echo $s->hidden, "\n";
class T { public int $t; public function __get($n) { return "magic $n"; } }
$t = new T;
try { echo $t->t, "\n"; } catch (Error $e) { echo $e->getMessage(), "\n"; }
unset($t->t);
try { echo $t->t, "\n"; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
$t->t = 3;
echo $t->t, "\n";
class W { public function __set($n, $v) { echo "W set $n\n"; $this->$n = $v; } }
$w = new W;
$w->q = 1;
var_dump($w);
