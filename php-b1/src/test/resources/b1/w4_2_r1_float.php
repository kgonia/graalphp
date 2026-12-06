<?php
class MutableFloat { public float $p; }
class ReadonlyFloat { public float $p; public readonly float $r; }
$m = unserialize('O:12:"MutableFloat":1:{s:1:"p";i:3;}');
var_dump($m->p);
$r = unserialize('O:13:"ReadonlyFloat":2:{s:1:"p";i:3;s:1:"r";i:4;}');
var_dump($r->p);
var_dump($r->r);
