<?php
class ExitDuringUncaught { function __destruct() { exit(90); } }
$x = new ExitDuringUncaught;
throw new Exception('uncaught');
