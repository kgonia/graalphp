<?php
class Box {
    public $p;
    public function combine($a, $b) { return "$a+$b"; }
    public static function scombine($a, $b) { return "S:$a+$b"; }
}

function sum(...$xs) {
    $t = 0;
    foreach ($xs as $x) $t += $x;
    return $t;
}

function genAll() {
    $a = [];
    $r1 = ($a[yield 'k1'] ??= yield 'v1');
    $r2 = ($a['x'] ??= yield 'skip');
    $cmp = (yield 'l') <=> (yield 'r');
    $b = new Box();
    $r3 = ($b->p = yield 'pv');
    $r4 = ($a[yield 'dk'] = yield 'dv');
    $mres = $b->{yield 'm'}(yield 'ma1', yield 'ma2');
    $sres = Box::{yield 'sm'}(yield 'sa1', yield 'sa2');
    $arr = [1, ...(yield 'u1'), ...(yield 'u2')];
    $total = sum(10, ...(yield 'cu1'), ...(yield 'cu2'));
    return [$r1, $r2, $cmp, $r3, $r4, $mres, $sres, $arr, $total, $a, $b->p];
}

$g = genAll();
$inputs = [
    'k1' => 'x',
    'v1' => 100,
    'skip' => 999,
    'l' => 7,
    'r' => 3,
    'pv' => 'hello',
    'dk' => 'y',
    'dv' => 200,
    'm' => 'combine',
    'ma1' => 'A',
    'ma2' => 'B',
    'sm' => 'scombine',
    'sa1' => 'C',
    'sa2' => 'D',
    'u1' => [2, 3],
    'u2' => ['k' => 4],
    'cu1' => [20, 30],
    'cu2' => [40],
];

while ($g->valid()) {
    $k = $g->current();
    echo "yielded: $k\n";
    $g->send($inputs[$k]);
}
echo "return => " . json_encode($g->getReturn()) . "\n";
