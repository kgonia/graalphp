<?php
class R2CompoundEdges { public $declared = 1; }
set_error_handler(function ($n, $s) { throw new ErrorException($s); });
$o = new R2CompoundEdges;
try { $o->a += 2; } catch (Throwable $e) { echo $e->getMessage(), "\n"; } var_dump($o->a);
try { $o->b .= 'x'; } catch (Throwable $e) { echo $e->getMessage(), "\n"; } var_dump($o->b);
unset($o->declared);
try { $o->declared++; } catch (Throwable $e) { echo $e->getMessage(), "\n"; } var_dump($o->declared);
try { $o->c = $undefined; } catch (Throwable $e) { echo $e->getMessage(), "\n"; } var_dump(property_exists($o, 'c'));
restore_error_handler();
echo 'clean', "\n";
