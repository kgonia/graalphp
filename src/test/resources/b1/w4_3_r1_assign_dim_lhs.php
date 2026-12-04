<?php
function rhs(){echo "rhs\n";return 1;}class A{public $x=[];}function boom(){echo "boom\n";throw new Exception;}try{$r=(boom()->x[0]=rhs());}catch(Throwable $e){echo "caught\n";}
