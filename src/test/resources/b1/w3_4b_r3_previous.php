<?php
function chainR3($e) {
    while ($e) { echo get_class($e), ':', $e->getMessage(), "\n"; $e = $e->getPrevious(); }
}
try { try { throw new Exception('a'); } finally { throw new ErrorException('b'); } }
catch (Exception $e) { chainR3($e); }
class DestructR3 { function __destruct() { throw new ErrorException('destructor'); } }
function unwindR3() { $o = new DestructR3; throw new Exception('unwind'); }
try { unwindR3(); } catch (Exception $e) { chainR3($e); }
set_error_handler(function ($n, $s) { throw new ErrorException($s); });
try { try { throw new Exception('first'); } finally { $x = $undef; } }
catch (Exception $e) { chainR3($e); }
try { try { try { throw new Exception('tail'); } finally { throw new ErrorException('middle'); } }
finally { throw new ErrorException('head'); } }
catch (Exception $e) { chainR3($e); }
