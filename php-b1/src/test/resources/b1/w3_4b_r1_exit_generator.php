<?php
function gen() { try { yield 1; } finally { echo "gen exits\n"; exit(23); } }
$g=gen(); $g->current(); echo "script\n";
