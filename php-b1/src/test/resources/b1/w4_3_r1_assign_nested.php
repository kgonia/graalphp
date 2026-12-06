<?php
class A{public array $p=[];}function recv($a){echo "recv\n";return $a;}function key1(){echo "key\n";return 0;}function rhs(){echo "rhs\n";return 2;} $a=new A;$a->p=[['x'=>1]];$copy=$a->p;$r=(recv($a)->p[key1()]['x']=rhs());echo json_encode([$copy,$a->p,$r]),"\n";
