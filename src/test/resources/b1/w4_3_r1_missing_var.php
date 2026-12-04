<?php
function f(&$x){}try{f(...$undef);}catch(Throwable $e){echo $e->getMessage(),"\n";}
