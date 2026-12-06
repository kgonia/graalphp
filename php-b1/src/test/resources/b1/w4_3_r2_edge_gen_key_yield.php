<?php
function g(&$key){ $arr=[...['z'=>1], $key=>(yield 'value')];var_dump($arr); }
$k='a';$g=g($k); echo $g->current(),"\n";$k='b';$g->send(4);
