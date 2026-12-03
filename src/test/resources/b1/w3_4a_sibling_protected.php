<?php
// P1-2: protected method callable from sibling class sharing declaring root
abstract class Root {
    protected function prot() { return 'Root'; }
    abstract protected function absProt();
}
class Mid extends Root {
    protected function absProt() { return 'Mid'; }
}
class Left extends Root {
    protected function absProt() { return 'Left'; }
    function on($o) { return $o->prot() . ':' . $o->absProt(); }
    function methodsOf($c) { return get_class_methods($c); }
}
class Right extends Mid {
    protected function prot() { return 'Right'; }
    protected function absProt() { return 'RightAbs'; }
}
$l = new Left;
echo $l->on(new Right), "\n";
var_dump($l->methodsOf('Right'));
