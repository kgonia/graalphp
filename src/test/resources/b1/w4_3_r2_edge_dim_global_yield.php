<?php
function key1(){echo "key\n";return 0;} function name1(){echo "global\n";return "items";}
function g(){ $v=($GLOBALS[name1()][key1()] = (yield "rhs")); var_dump($v); }
$g=g();echo $g->current(),"\n";$g->send(2);var_dump($GLOBALS['items']);
