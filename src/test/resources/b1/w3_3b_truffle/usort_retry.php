<?php
// usort/uasort/uksort retry a false with the operands swapped (php_array_user_compare_unstable): the retry reads both
// buckets again, so a reference element whose variable the first call assigned is read at its current value, never
// as the object the first call's assignment destroyed. (Truffle PHP does not reuse spl_object_ids: none printed.)

class Bx {
    public $n = 'live';
    function __destruct() { echo "[destructed]"; }
}

function shown($v) { return is_object($v) ? 'object:' . var_export($v->n ?? null, true) : var_export($v, true); }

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
    echo "\n", json_encode($a), "\n";
    unset($o, $a);
}

echo "-- uksort\n";
$a = ['b' => 1, 'a' => 2];
uksort($a, function ($x, $y) { echo "($x,$y)"; return false; });
echo "\n", json_encode($a), "\n";
echo "done\n";
