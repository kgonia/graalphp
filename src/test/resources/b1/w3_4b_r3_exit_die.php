<?php
class DieR3 { function __destruct() { echo "destructor die\n"; die; } }
$o = new DieR3;
exit(4);
