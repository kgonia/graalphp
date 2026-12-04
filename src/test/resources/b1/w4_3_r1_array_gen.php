<?php
function entries(){echo "iter\n";yield 1;}
function g(){ $x=[...entries(),(yield 'pause')]; echo json_encode($x),"\n"; }
$g=g();echo $g->current(),"\n"; $g->send(2);
function bad(){try{$x=[...42,(yield 'bad-pause')];}catch(Throwable $e){echo get_class($e),"\n";}} $g=bad();echo "first=", $g->current(),"\n";$g->send(2);
