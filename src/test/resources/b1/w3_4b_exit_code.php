<?php
// exit(int) ends the script with that status and prints nothing; die is the same function.
register_shutdown_function(function () { echo "shutdown sees the status\n"; });
echo "before\n";
function stop() { @die(3); }
stop();
echo "after\n";
