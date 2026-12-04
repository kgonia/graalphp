<?php

class BaseStat {
    public static int|string $x = 10;
    public static array $bag = ['a' => 1];
    public static ?string $opt = null;
    protected static int $prot = 5;

    public static function readProt(string $cls, string $name): int {
        return $cls::$$name;
    }
}

class SubStat extends BaseStat {
    public static int $y = 20;
}

class Holder {
    public function __construct(public ?string $cls) {}
    public function target(): ?string { return $this->cls; }
}

$cls = BaseStat::class;
$sub = SubStat::class;
$px = 'x';
$pbag = 'bag';
$popt = 'opt';

// Basic dynamic class / dynamic prop / both
var_dump($cls::$x, BaseStat::$$px, $cls::$$px, $sub::$y, $sub::$x);
var_dump(BaseStat::readProt(SubStat::class, 'prot'));

// Write, compound assign, **=, ??, ??=, ++/--
$cls::$x = 12;
BaseStat::$$px += 8;
$cls::$$px **= 2;
var_dump(BaseStat::$x);

$cls::$$px++;
++$cls::$x;
--BaseStat::$$px;
var_dump(BaseStat::$x);

$cls::$opt ??= 'default';
$cls::$$popt ??= 'ignored';
var_dump(BaseStat::$opt);

$cls::$$pbag['b'] = 2;
$cls::$bag['a'] += 5;
var_dump(BaseStat::$bag);

// isset / empty
var_dump(isset($cls::$x), isset($cls::$$px), isset($cls::$nope), empty($cls::$opt), empty($cls::$nope));

// Evaluation order: class, property name, rhs
function step(string $tag, string $val): string {
    echo "step:$tag\n";
    return $val;
}
(step('cls', BaseStat::class))::${step('prop', 'opt')} = step('rhs', 'ordered');
var_dump(BaseStat::$opt);

// Nullsafe object feeding static property: $a?->m()::$s
$h1 = new Holder(BaseStat::class);
$h2 = null;
var_dump($h1?->target()::$x);
var_dump($h2?->target()::$x);

// Error cases: unset static property, undefined static property
foreach ([
    fn() => (function () use ($cls, $px) { unset($cls::$$px); })(),
    fn() => $cls::$missing,
    fn() => $cls::${'missing'},
] as $i => $fn) {
    try {
        $fn();
        echo "err $i: ok\n";
    } catch (Throwable $e) {
        echo "err $i: " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}
