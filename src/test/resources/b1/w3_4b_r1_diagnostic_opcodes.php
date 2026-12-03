<?php
set_error_handler(function ($n,$s) { throw new ErrorException($s); });
$arr=[]; try { $arr[]=$missing+1; } catch (ErrorException $e) {} var_dump(count($arr));
function f() { echo "must not run\n"; }
try { f($another); } catch (ErrorException $e) { echo "caught before call\n"; }
restore_error_handler();
