<?php
echo "loading Named\n";
trait Named { function name() { return static::class; } }
