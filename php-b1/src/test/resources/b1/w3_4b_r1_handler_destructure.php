<?php
class D { function __destruct() { echo "destruct\n"; } }
function source() { return [new D]; }
set_error_handler(function () { throw new Exception('handler'); });
try { [$a, $b]=source(); } catch (Exception $e) { echo "caught\n"; }
unset($a); echo "after\n";
function g() { try { [$x, $y]=source(); } catch (Exception $e) { echo "gen caught\n"; } unset($x); yield 1; }
$g=g(); $g->next(); unset($g); restore_error_handler();
