<?php
class D { function __destruct() { echo "drop\n"; } }
final class FinalHolder {
    function __construct(public readonly D $d) {}
    function touch() { $v = &$this->d; unset($v); echo "inside\n"; }
}
class PlainHolder {
    function __construct(public readonly D $d) {}
    function touch() { $v = &$this->d; unset($v); echo "inside\n"; }
}
$c = new FinalHolder(new D); $c->touch(); unset($c); echo "after\n";
$p = new PlainHolder(new D); $p->touch(); unset($p); echo "after\n";
