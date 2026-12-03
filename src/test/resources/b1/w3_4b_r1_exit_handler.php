<?php
set_error_handler(function () { echo "handler exits\n"; exit(26); });
class X { function __destruct() { echo "dtor\n"; echo $undefined; } }
$x=new X; echo "script\n";
