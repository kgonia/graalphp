<?php
function rhs(){echo "rhs\n";return 1;} function key1(){echo "key\n";return 0;} function recv(){echo "recv\n";return null;} try {$x=(recv()->p[key1()]=rhs());}catch(Throwable $e){echo get_class($e),' ',$e->getMessage(),"\n";}
