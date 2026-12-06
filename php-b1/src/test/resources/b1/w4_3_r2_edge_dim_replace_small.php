<?php
class Box {public $p=[];}
function g(&$b){$p="p";$v=($b->{$p}[0] = (yield "rhs"));var_dump($v);}
$b=new Box; $g=g($b); $g->current(); $b=new Box; $g->send(9); var_dump($b->p);
