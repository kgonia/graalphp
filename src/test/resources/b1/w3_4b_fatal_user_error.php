<?php
// an unhandled E_USER_ERROR is fatal: the script stops, no destructor runs, shutdown functions do
class Kept { public function __destruct() { echo "destructor does not run\n"; } }
$kept = new Kept();
register_shutdown_function(function () { echo "shutdown runs\n"; });
echo "before\n";
trigger_error('stop here', E_USER_ERROR);
echo "not reached\n";
