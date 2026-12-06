<?php
class ExitR3 { function __destruct() { echo "destructor exit\n"; exit; } }
$o = new ExitR3;
throw new Exception('uncaught');
