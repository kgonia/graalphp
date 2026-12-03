<?php
class X { public $self; function __destruct() { echo "cycle exits\n"; exit(25); } }
$x=new X; $x->self=$x; unset($x); echo "script\n";
