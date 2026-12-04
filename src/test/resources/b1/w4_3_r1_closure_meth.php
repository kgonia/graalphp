<?php
$f=fn($v)=>$v+1;$m='__invoke';try{echo $f->$m(...[3]),"\n";}catch(Throwable $e){echo $e->getMessage(),"\n";}
