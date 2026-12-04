<?php
class A {public $p=[1];}function f(&$x){$x=4;} $a=new A;$b=$a->p;f(...$a->p);echo json_encode([$a->p,$b]),"\n";f(...$undef);
