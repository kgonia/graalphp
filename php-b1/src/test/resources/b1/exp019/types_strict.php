<?php
declare(strict_types=1);
interface Shape {}
class Sq implements Shape {}
class_alias('Sq', 'Square');
function ti(int $i): int { return $i; }
function tf(float $f): float { return $f; }
function ts(?string $s): ?string { return $s; }
function tb(bool $b): bool { return $b; }
function tu(int|string $u): int|string { return $u; }
function tshape(Shape $s): Shape { return $s; }
function tsq(Square|int $s): Square|int { return $s; }
function bad(): int { return '5'; }
function badShape(): Shape { return new stdClass; }
function tn(int ...$n): int { return array_sum($n); }
for ($r = 0; $r < 2; $r++) {
    echo var_export(tf(5), true), ' ', var_export(ts(null), true), ' ', var_export(tu('x'), true), ' ', get_class(tshape(new Sq)),
        ' ', get_class(tsq(new Sq)), ' ', tsq(3), ' ', tn(1, 2, 3), "\n";
    foreach ([fn() => ti('5'), fn() => ti(5.0), fn() => tf('1.5'), fn() => ts(5), fn() => tb(0), fn() => tu(1.5), fn() => tshape('Sq'),
              fn() => tsq('3'), fn() => bad(), fn() => badShape(), fn() => tn(1, '2')] as $c) {
        try { $c(); echo "ok\n"; } catch (TypeError $e) { echo preg_replace('/, called in .*/', '', $e->getMessage()), "\n"; }
    }
}
