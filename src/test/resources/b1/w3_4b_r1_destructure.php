<?php
class D { function __construct(public $n) {} function __destruct() { echo "destruct {$this->n}\n"; } }
class AA implements ArrayAccess {
 function offsetExists($k): bool { return true; }
 function offsetGet($k): mixed { echo json_encode(array_values(array_filter(array_keys($GLOBALS), fn($s) => $s[0] === '#'))), "\n"; throw new Exception('boom'); }
 function offsetSet($k,$v): void {} function offsetUnset($k): void {}
}
function src() { return [new D('elem'), new AA]; }
function f() { try { [$a, [$b]] = src(); } catch (Exception $e) { echo "caught\n"; } unset($a); echo "end f\n"; }
f(); echo "after f\n";
try { [$x, [$y]] = src(); } catch (Exception $e) { echo "caught top\n"; } unset($x);
try { foreach ([src()] as [$x, [$y]]) {} } catch (Exception $e) { echo "caught each\n"; } unset($x);
echo json_encode(array_values(array_filter(array_keys($GLOBALS), fn($s) => $s[0] === '#'))), "\n";
