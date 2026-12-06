<?php
// A comparison callback returning false is retried with the operands swapped (php_array_user_compare_unstable):
// the retry reads both buckets again, so a reference element whose variable the first call assigned is read at its
// current value, never as the object the first call's assignment destroyed (array_udiff, array_uintersect, usort,
// uasort); the object ids handed out afterwards stay distinct.

class Bx {
    public $n = 'live';
    function __destruct() { echo "[destructed]"; }
}

function shown($v) { return is_object($v) ? 'object:' . var_export($v->n ?? null, true) : var_export($v, true); }

function ids() {
    $a = new stdClass; $b = new stdClass; $c = new stdClass;
    echo ' ids ', spl_object_id($a), ' ', spl_object_id($b), ' ', spl_object_id($c), "\n";
}

foreach (['array_udiff', 'array_uintersect'] as $f) {
    echo "-- $f\n";
    $o = new Bx();
    $r = $f([&$o, 5], [7], function ($x, $y) {
        global $o;
        echo '(', shown($x), ',', shown($y), ')';
        $o = 'cleared';
        return false;
    });
    echo "\n", json_encode($r);
    ids();
    unset($o, $r);
}

foreach (['usort', 'uasort'] as $f) {
    echo "-- $f\n";
    $o = new Bx();
    $a = [&$o, 5];
    $f($a, function ($x, $y) {
        global $o;
        echo '(', shown($x), ',', shown($y), ')';
        $o = 'cleared';
        return false;
    });
    echo "\n", json_encode($a);
    ids();
    unset($o, $a);
}

echo "-- array_udiff, the retry's own assignment\n";
$o = new Bx();
$calls = 0;
$r = array_udiff([&$o, 5], [7], function ($x, $y) use (&$calls) {
    global $o;
    echo '(', shown($x), ',', shown($y), ')';
    if (++$calls === 2) {
        $o = 'second';
    }
    return false;
});
echo "\n", json_encode($r);
ids();
echo "done\n";
