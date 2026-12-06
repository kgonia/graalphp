<?php
// Krok B: ob_start's flags (php-src main/output.c): a buffer may be cleanable, flushable, removable, or none
ob_start(null, 0, 0);
echo "a";
var_dump(ob_flush(), ob_clean(), ob_end_clean(), ob_end_flush());
$x = ob_get_clean();
echo "\n[", var_export($x, true), "] level ", ob_get_level(), "\n";
ob_start(null, 0, PHP_OUTPUT_HANDLER_CLEANABLE);
echo "b";
var_dump(ob_clean(), ob_flush());
var_dump(ob_get_flush());
echo "\nlevel ", ob_get_level(), "\n";
ob_start(null, 0, PHP_OUTPUT_HANDLER_REMOVABLE | 0x0f);
echo "c";
$s = ob_get_status();
echo "\n";
var_dump(ob_end_flush());
echo "flags ", $s['flags'], " level ", ob_get_level(), "\n";
ob_start(null, 0, PHP_OUTPUT_HANDLER_FLUSHABLE);
echo "d";
var_dump(ob_flush());
