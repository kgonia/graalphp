<?php
// The recursive array builtins on cycles and shared references, and the sorting/diff builtins when a comparison
// assigns the variable a reference element binds: cyclic arrays throw "Recursion detected" (array_walk_recursive
// included), references shared outside the arrays merge as PHP merges them (array_replace_recursive keeps php-src's
// odd-reference-count test), and a comparison reads the reference's current value (the object it held is gone).

function show($label, $value) { echo $label, ': ', json_encode($value), "\n"; }
function attempt($label, $f) {
    try { show($label, $f()); } catch (Error $e) { echo $label, ': ', $e->getMessage(), "\n"; }
}

echo "-- array_walk_recursive on cycles\n";
$self = [1, 'self' => &$self];
try {
    array_walk_recursive($self, function ($v, $k) { echo "visit $k=$v\n"; });
    echo "walked\n";
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
$q = [2];
$p = [1, 'q' => &$q];
$q = [2, 'p' => &$p];
try {
    array_walk_recursive($p, function ($v, $k) { echo "visit $k=$v\n"; });
    echo "walked\n";
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
unset($self['self'], $p['q'], $q['p']);
$copy = [1, [2, [3]]];
$alias = $copy;
array_walk_recursive($copy, function (&$v, $k) { $v *= 10; });
show('walked copy', $copy);
show('its alias', $alias);

echo "-- array_merge_recursive with shared references\n";
$v = 1;
$a = ['k' => &$v];
attempt('merge ref to scalar', function () use ($a) { return array_merge_recursive($a, $a); });
$w = &$v;
attempt('merge ref, aliased', function () use ($a) { return array_merge_recursive($a, $a); });
unset($w);
attempt('merge ref and value', function () use ($a) { return array_merge_recursive($a, ['k' => 2]); });
$inner = ['x' => 1];
$m = ['k' => &$inner];
attempt('merge ref to array', function () use ($m) { return array_merge_recursive($m, $m); });
$x = ['k' => &$x];
attempt('merge cycle', function () use ($x) { return array_merge_recursive($x, $x); });
unset($x['k']);

echo "-- array_replace_recursive with shared references\n";
$sub = [1];
$b = ['k' => &$sub];
try { show('replace odd count', array_replace_recursive($b, $b)); } catch (Error $e) { echo 'replace odd count: ', $e->getMessage(), "\n"; }
$w2 = &$sub;
try { show('replace even count', array_replace_recursive($b, $b)); } catch (Error $e) { echo 'replace even count: ', $e->getMessage(), "\n"; }
unset($w2);
try { show('replace ref and value', array_replace_recursive($m, ['k' => ['y' => 2]])); } catch (Error $e) { echo $e->getMessage(), "\n"; }
$y = ['k' => &$y];
try { show('replace cycle', array_replace_recursive($y, $y)); } catch (Error $e) { echo 'replace cycle: ', $e->getMessage(), "\n"; }
unset($y['k']);

echo "-- comparisons that assign a reference's variable\n";
class Box {
    public $v;
    function __construct($v) { $this->v = $v; }
    function __toString() {
        global $o;
        echo "[str {$this->v}]";
        $o = 'z';
        return (string) $this->v;
    }
    function __destruct() { echo "[gone {$this->v}]"; }
}
$o = new Box('b');
$sorted = [&$o, new Box('a'), 'c'];
array_multisort($sorted, SORT_STRING);
echo "\n";
show('multisort', array_map('strval', $sorted));
unset($sorted);
echo "\n";

$o = new Box('m');
$r = array_udiff([&$o, 'k', 'a'], ['a'], function ($x, $y) {
    global $o;
    $o = 'n';
    return strcmp($x, $y);
});
echo "\n";
show('udiff', array_values($r));
unset($r);

$o = new Box('p');
$r = array_udiff_assoc(['k' => &$o, 'l' => 'q'], ['k' => 'n', 'l' => 'q'], ['k' => 'p', 'l' => 'q'], function ($x, $y) {
    global $o;
    $o = 'n';
    return strcmp($x, $y);
});
echo "\n";
show('udiff_assoc', $r);
unset($r);

$o = new Box('s');
$r = array_uintersect_assoc(['k' => &$o], ['k' => 'n'], ['k' => 'n'], function ($x, $y) {
    global $o;
    $o = 'n';
    return strcmp($x, $y);
});
echo "\n";
show('uintersect_assoc', $r);
echo "\nids: ", spl_object_id(new Box('t')), ' ', spl_object_id(new Box('u')), "\n";
echo "done\n";
