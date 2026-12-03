<?php
set_error_handler(function ($no, $str) { throw new ErrorException($str); });
function probe($kind, $key) {
    $out = []; $o = new stdClass; $o->n = 8; $o->list = new stdClass; $arr = []; $acc = [];
    try {
        switch ($kind) {
            case 0: $out[$key] = $missing; break;
            case 1: $o->n = $undef; break;
            case 2: $arr[$key] = $undef; break;
            case 3: $o->list->n = $undef; break;
            case 4: for ($i = 0; $i < 2; $i++) $acc[$i] = $nope; break;
        }
        echo 'swallowed';
    } catch (ErrorException $e) { echo $kind, ': ', $e->getMessage(), "\n"; }
    try { $arr[$key] = $undef2; } catch (ErrorException $e) { echo 'next: ', $e->getMessage(), "\n"; }
}
for ($j = 0; $j < 5; $j++) probe($j, 'k');
class Holder {
    public $items = [];
    function run($k) { try { $this->items[$k] = $absent; } catch (ErrorException $e) { echo 'this: ', $e->getMessage(), "\n"; } }
}
(new Holder)->run('k');
$out = []; $key = 'top';
try { $out[$key] = $topMissing; } catch (ErrorException $e) { echo 'top: ', $e->getMessage(), "\n"; }
restore_error_handler();
echo 'clean', "\n";
