<?php
echo "loading Ser\n";
class Ser { public $x = 1; function __wakeup() { echo "woke\n"; } }
