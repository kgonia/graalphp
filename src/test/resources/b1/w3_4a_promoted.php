<?php
class Point {
    public $z = 0;
    public function __construct(public int $x = 0, protected ?int $y = null, private $tag = "t") { echo "ctor\n"; }
    public function tag() { return $this->tag; }
}
$p = new Point(1, 2);
var_dump($p);
echo $p->tag(), "\n";
class P3 extends Point { public function __construct(public string $name) { parent::__construct(5); } }
var_dump(new P3("n"));
try { new Point("abc"); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
