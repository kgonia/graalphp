<?php
// list() and [] destructuring read each target's element in order (FETCH_LIST_R).
[$a, $b] = [1, 2];
list($c, , $d) = ['c', 'skipped', 'd'];
[, $second] = ['first', 'second'];
['x' => $x, 'y' => $y] = ['y' => 'Y', 'x' => 'X'];
[[$p, $q], [, $r]] = [[1, 2], [3, 4]];
var_dump($a, $b, $c, $d, $second, $x, $y, $p, $q, $r);

[$a, $b] = [$b, $a];
echo "swapped: $a $b\n";

// missing keys warn; a non-array source gives null silently
[$m, $n] = [1];
var_dump($m, $n);
[$s, $t] = 'string';
[$u] = null;
[$v] = 42;
var_dump($s, $t, $u, $v);

// targets can be elements and properties
$arr = [];
$obj = new stdClass();
[$arr[0], $arr['k'], $obj->prop] = ['zero', 'kay', 'property'];
var_dump($arr, $obj);

// an ArrayAccess source is asked with offsetGet
class Pairs implements ArrayAccess {
    public function offsetExists($k): bool { echo "exists($k) "; return true; }
    public function offsetGet($k): mixed { echo "get($k) "; return "v$k"; }
    public function offsetSet($k, $v): void {}
    public function offsetUnset($k): void {}
}
[0 => $first, 'two' => $two] = ['first', 'two' => 'II'];
[0 => $g0, 1 => $g1] = new Pairs();
echo "\n";
var_dump($first, $two, $g0, $g1);

// foreach with destructuring targets
$rows = [['ann', 31, 'x'], ['bob', 42, 'y']];
foreach ($rows as [$name, $age]) echo "$name is $age\n";
foreach ($rows as $i => [, $age, $tag]) echo "$i: $age $tag\n";
foreach ([['id' => 1, 'v' => 'one'], ['id' => 2, 'v' => 'two']] as ['id' => $id, 'v' => $val]) echo "$id=$val\n";
foreach ([[[1, 2]], [[3, 4]]] as [[$l, $rr]]) echo $l + $rr, "\n";

// a source variable assigned by its own list is read before it changes
$self = [5, 6];
[$self, $other] = $self;
var_dump($self, $other);

// destructors of the held source run when the list is done (D17)
class Noisy { public function __construct(public $id) {} public function __destruct() { echo "destruct {$this->id}\n"; } }
function source() { return [new Noisy(1), new Noisy(2)]; }
[$keep] = source();
echo "kept {$keep->id}\n";
unset($keep);
echo "end\n";
