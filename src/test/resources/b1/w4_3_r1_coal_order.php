<?php
class A{public array $p=[];}
function recv($a){echo "recv\n";return $a;}
function prop(){echo "prop\n";return "p";}
function key1(){echo "key\n";return 1;}
$a=new A; $r=(recv($a)->{prop()}[key1()] ??= 7); echo "$r\n";
