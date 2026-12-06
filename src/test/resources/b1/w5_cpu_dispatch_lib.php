<?php
if ($which === 1) {
    class Shape { function area() { return 1; } protected function secret() { return "p1"; } private function hidden() { return "h1"; }
        function reveal() { return $this->secret() . $this->hidden(); } function __call($n, $a) { return "call1:$n:" . count($a); } }
} else {
    class Shape { function area() { return 2; } protected function secret() { return "p2"; } private function hidden() { return "h2"; }
        function reveal() { return $this->secret() . $this->hidden(); } function __call($n, $a) { return "call2:$n:" . count($a); } }
}
class Sq extends Shape { function area() { return 4; } function reveal() { return "sq:" . parent::reveal(); } }
class Ci extends Shape { protected function secret() { return "ci"; } }
$out = [];
foreach ([new Shape, new Sq, new Ci, new Shape, new Sq] as $s) $out[] = $s->area() . $s->reveal() . $s->foo(1) . $s->bar() . $s->foo();
echo implode(",", $out), "\n";
