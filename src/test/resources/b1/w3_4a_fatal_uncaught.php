<?php
// an uncaught TypeError from __get for an unset typed property ends the script (exit 255)
class T { public int $t; public function __get($n) { return "magic $n"; } }
$t = new T;
unset($t->t);
echo "before\n";
echo $t->t, "\n";
echo "never\n";
