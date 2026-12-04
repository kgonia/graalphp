<?php
class A{private static $x;}function rhs(){echo "rhs\n";return 9;}try{$r=(A::$x=rhs());}catch(Throwable $e){echo $e->getMessage(),"\n";}try{$r=(A::$x ??= rhs());}catch(Throwable $e){echo $e->getMessage(),"\n";}
