<?php
class A{public int $x;} class B{public ?int $x=null;} $o=new B;$r=&$o->x;$z=($r ??= "42");var_dump($z,$r);$o=new B;$a=[&$o->x];$z=($a[0] ??= "42");var_dump($z,$a[0]);$z=($a[0]="43");var_dump($z,$a[0]);
