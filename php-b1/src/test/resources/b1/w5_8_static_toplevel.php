<?php
function bump() { static $calls = 0; return ++$calls; }
static $counter = 0;
static $a = 1, $b = [2, 3];
$counter++;
echo $counter, " ", $a, " ", count($b), "\n";
$counter += 5;
echo $counter, "\n";
bump(); echo bump(), "\n";
$f = function () { static $n = 0; return ++$n; };
$f(); echo $f(), "\n";
var_dump(isset($counter), $GLOBALS['counter'] ?? 'unset');
include __DIR__ . '/w5_8_static_toplevel_inc.php';
echo "done\n";
