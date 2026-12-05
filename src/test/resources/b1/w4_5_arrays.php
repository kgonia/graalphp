<?php
class Offsets implements ArrayAccess {
    public $data = [];
    function offsetGet($key): mixed { return $this->data[$key]; }
    function offsetSet($key, $value): void {
        if ($key === null) $this->data[] = $value;
        else $this->data[$key] = $value;
    }
    function offsetExists($key): bool { return isset($this->data[$key]); }
    function offsetUnset($key): void { unset($this->data[$key]); }
    function exercise() { $this['k'] = 1; unset($this['k']); return $this[] = 9; }
}
function offsets($o) { return $o; }
$o = new Offsets;
var_dump(offsets($o)[] = 'first', offsets($o)['second'] = 'two', $o->exercise());
echo json_encode($o->data), "\n";
$x = 'old';
$a = [4 => null, 'x' => &$x];
$b = [4 => 5, 0 => 2, 'y' => &$x];
$c = $a + $b;
$c[0] = 3;
$x = 'new';
echo json_encode([$a, $b, $c, array_first($c), array_last($c), array_first([]), array_last([])]), "\n";
$ref = &$c[];
$ref = 7;
echo json_encode($c), "\n";
