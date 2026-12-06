<?php
function cls() { echo "class\n"; return "Absent"; }
function g() { try { cls()::{(yield "method")}(); } catch (Throwable $e) { echo $e->getMessage(),"\n"; } }
$g=g(); var_dump($g->current()); $g->send('f');
