<?php
// The callback builtins under PHP code that changes their inputs: a method callback whose object loses its last
// variable during the call, arrays the callback changes, __toString values in the internal string comparisons,
// destructors of the temporaries, and exceptions out of a walk.

function show($label, $value) { echo $label, ': ', json_encode($value), "\n"; }

class Cmp {
    public $calls = 0;
    function compare($a, $b) {
        global $cmp;
        $this->calls++;
        $cmp = null;
        return $a < $b ? -1 : ($a > $b ? 1 : 0);
    }
    function __destruct() { echo "Cmp destructed after {$this->calls} calls\n"; }
}

class Label {
    public $text;
    function __construct($text) { $this->text = $text; }
    function __toString() { echo "[str {$this->text}]"; return $this->text; }
}

echo "-- a method callback whose object's variable is cleared\n";
$cmp = new Cmp();
$r = array_udiff([3, 1, 2], [2], [$cmp, 'compare']);
show('udiff', $r);
$cmp = new Cmp();
$r = array_diff_ukey(['b' => 1, 'a' => 2], ['a' => 3], [$cmp, 'compare']);
show('diff_ukey', $r);
$cmp = new Cmp();
$r = array_uintersect_assoc(['x' => 1, 'y' => 2], ['x' => 1, 'y' => 3], [$cmp, 'compare']);
show('uintersect_assoc', $r);
$cmp = new Cmp();
$tree = [1, [2, 3]];
array_walk_recursive($tree, [$cmp, 'compare']);
show('walked', $tree);

echo "-- a callback that changes the arrays it compares\n";
$first = [5, 4, 3];
$second = [4];
$r = array_udiff($first, $second, function ($a, $b) {
    global $first, $second;
    $first[] = 100;
    $second = 'gone';
    return $a < $b ? -1 : ($a > $b ? 1 : 0);
});
show('result', $r);
show('first now', $first);
show('second now', $second);

echo "-- __toString in the internal comparisons\n";
$labels = ['k1' => new Label('b'), 'k2' => new Label('a'), 'k3' => new Label('c')];
$r = array_diff_uassoc($labels, ['k1' => 'b', 'k3' => 'x'], 'strcmp');
echo "\n";
show('diff_uassoc', array_keys($r));
$r = array_uintersect(['a', 'b', 'c'], [new Label('b'), new Label('c')], 'strcmp');
echo "\n";
show('uintersect', $r);
$r = array_udiff_uassoc($labels, ['k2' => 'a'], 'strcmp', 'strcmp');
echo "\n";
show('udiff_uassoc', array_keys($r));
$keys = ['z' => 1, 'y' => 2];
array_multisort($labels, SORT_STRING);
echo "\n";
show('multisorted', array_values(array_map('strval', $labels)));
echo "\n";

echo "-- exceptions\n";
function thrower($a, $b) { if ($a === 'boom' || $b === 'boom') throw new Exception('compare failed'); return strcmp($a, $b); }
try { array_udiff(['a', 'boom'], ['c'], 'thrower'); } catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }
try { array_diff_uassoc(['a' => 1], ['boom' => 1], 'thrower'); } catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }
try { array_uintersect_uassoc(['a' => 'x'], ['a' => 'boom'], 'thrower', 'strcmp'); } catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }
$nested = ['a' => ['b' => 1, 'c' => 2], 'd' => 3];
try {
    array_walk_recursive($nested, function (&$v, $k) { if ($k === 'c') throw new Exception("at $k"); $v = "seen $v"; });
} catch (Exception $e) { echo 'Exception: ', $e->getMessage(), "\n"; }
show('walk stopped', $nested);
$array = [new Label('q'), new Label('p')];
try { array_multisort($array, SORT_STRING, [1]); } catch (ValueError $e) { echo 'ValueError: ', $e->getMessage(), "\n"; }
show('done', true);
