<?php
class X { function __construct(public $n) {} function __destruct() { echo "dtor {$this->n}\n"; exit(16); } }
$x=new X('first'); $y=new X('last'); echo "script\n";
