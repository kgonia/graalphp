<?php
function gen() { try { yield 1; } finally { echo "must not run generator finally\n"; } }
$g=gen(); $g->current();
class D { function __destruct() { echo "must not run destructor\n"; } }
$d=new D;
class X { function __destruct() { echo "exit\n"; exit(27); } }
$x=new X;
