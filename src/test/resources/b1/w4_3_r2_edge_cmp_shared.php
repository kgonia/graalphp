<?php
function one($n) { return [$n]; }
$x = [one(1)]; $y = [$x];
try { var_dump($x <=> $y); } catch (Throwable $e) { echo $e->getMessage(),"\n"; }
try { var_dump($y <=> $x); } catch (Throwable $e) { echo $e->getMessage(),"\n"; }
var_dump($x <=> $x);
