<?php
abstract class Shape {
    public $name;
    protected $sides = 0;
    private $secret = "shape";
    const KIND = "shape";
    public function __construct($name) { $this->name = $name; }
    abstract public function area();
    public function describe() { return static::class . " " . $this->name . " sides=" . $this->sides . " secret=" . $this->secret . " kind=" . static::KIND . "/" . self::KIND; }
    public function getSecret() { return $this->secret; }
}
interface HasCorners { const CORNERS = true; public function corners(); }
class Rect extends Shape implements HasCorners {
    protected $sides = 4;
    private $secret = "rect";
    const KIND = "rect";
    private $w; private $h;
    public function __construct($name, $w = 2, $h = 3) { parent::__construct($name); $this->w = $w; $this->h = $h; }
    public function area() { return $this->w * $this->h; }
    public function corners() { return 4; }
    public function mySecret() { return $this->secret; }
}
final class Square extends Rect {
    public function __construct($s) { parent::__construct("square", $s, $s); }
    public function describe() { return "[" . parent::describe() . "]"; }
}
$r = new Rect("r");
echo $r->describe(), "\n", $r->area(), "\n", $r->getSecret(), " ", $r->mySecret(), "\n";
$s = new Square(5);
echo $s->describe(), " ", $s->area(), " ", $s->corners(), "\n";
var_dump($s instanceof Shape, $s instanceof HasCorners, $s instanceof Rect, $r instanceof Square);
var_dump($s);
print_r($r); echo "\n";
var_dump((array)$r);
var_dump(get_object_vars($r));
echo get_class($s), " ", get_parent_class($s), " ", Square::KIND, " ", Square::CORNERS, " ", HasCorners::CORNERS, "\n";
try { $r->secret = 1; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { echo $r->sides; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { new Shape("x"); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { new HasCorners(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
$cls = "Rect";
$o = new $cls("dyn");
echo $o::KIND, " ", $o instanceof $cls ? "yes" : "no", "\n";
echo serialize($r), "\n";
$u = unserialize(serialize($r));
var_dump($u == $r, $u->mySecret());
class P { private $p = 'P'; function getP() { return $this->p; } function setP($v) { $this->p = $v; } }
class C extends P { public $p = 'C'; }
$c = new C;
echo $c->p, $c->getP(), "\n";
$c->setP('x');
echo $c->p, $c->getP(), "\n";
var_dump($c);
class D extends P {}
$d = new D;
$d->p = 'dyn';
var_dump($d);
echo $d->getP(), "\n";
