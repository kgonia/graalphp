<?php
class X { public static $hold; function __destruct() { echo "static exits\n"; exit(24); } }
X::$hold=new X; echo "script\n";
