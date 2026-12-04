<?php
$a=1;$z=[&$a];unset($a);$b=[...$z];$b[0]=42;echo $z[0],"\n";
