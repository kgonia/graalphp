<?php
date_default_timezone_set('UTC');

echo "=== Static Factories & getLastErrors ===\n";
var_dump(DateTime::getLastErrors());
$f1 = DateTimeImmutable::createFromFormat('!Y-m-d H:i:s.u', '2024-02-29 08:09:10.004200', new DateTimeZone('UTC'));
echo "f1: ", $f1->format('Y-m-d H:i:s.u e'), "\n";
var_dump(DateTimeImmutable::getLastErrors());

$f2 = DateTime::createFromFormat('Y-m-d', '2024-02-31', new DateTimeZone('UTC'));
echo "f2 overflow: ", $f2->format('Y-m-d'), "\n";
var_dump(DateTime::getLastErrors());

$f3 = DateTimeImmutable::createFromFormat('Y-m-d', 'invalid');
var_dump($f3, DateTimeImmutable::getLastErrors());

$fromMut = DateTimeImmutable::createFromMutable($f2);
$fromImm = DateTime::createFromImmutable($f1);
$fromIf1 = DateTime::createFromInterface($f1);
$fromIf2 = DateTimeImmutable::createFromInterface($f2);
echo "conversions: ", get_class($fromMut), " ", $fromMut->format('Y-m-d'), " | ",
    get_class($fromImm), " ", $fromImm->format('Y-m-d H:i:s.u'), " | ",
    get_class($fromIf1), " | ", get_class($fromIf2), "\n";

foreach ([0, -1, 1700000000, 1700000000.123456, -0.25, 1.9999999] as $ts) {
    $t = DateTimeImmutable::createFromTimestamp($ts);
    echo "ts($ts) => ", $t->format('Y-m-d H:i:s.u e'), " [", $t->getTimestamp(), ", ", $t->getMicrosecond(), "]\n";
}

echo "=== Diff, Comparisons, Clone, Dump, Serialize & __set_state ===\n";
$a = new DateTime('2024-06-01 12:00:00.100000', new DateTimeZone('UTC'));
$b = new DateTimeImmutable('2024-06-01 14:00:00.100000', new DateTimeZone('+02:00'));
$c = new DateTimeImmutable('2024-06-01 12:00:00.200000', new DateTimeZone('UTC'));
var_dump($a == $b, $a === $b, $a <= $b, $a >= $b, $a <=> $b, $a < $c, $c > $b, $c <=> $a);
var_dump($a == '2024-06-01', $a == new stdClass());

$diff1 = $a->diff(new DateTimeImmutable('2025-07-03 15:04:05.600000', new DateTimeZone('UTC')));
echo "diff1: ", $diff1->format('%R %Y-%M-%D %H:%I:%S.%F (%a days)'), "\n";
$diff2 = (new DateTimeImmutable('2025-07-03 15:04:05.600000 UTC'))->diff($a);
$diff2Abs = (new DateTimeImmutable('2025-07-03 15:04:05.600000 UTC'))->diff($a, true);
echo "diff2: ", $diff2->format('%R %y-%m-%d (%a)'), " | abs: ", $diff2Abs->format('%R %y-%m-%d (%a)'), "\n";

$cl = clone $a;
$cl->modify('+1 day');
echo "orig vs clone: ", $a->format('Y-m-d'), " vs ", $cl->format('Y-m-d'), "\n";

var_dump($a);
print_r($b);
echo json_encode($a), "\n";
var_dump(get_object_vars($a), (array)$a);
$ser = serialize([$a, $b]);
echo $ser, "\n";
$unser = unserialize($ser);
echo "unser: ", $unser[0]->format('Y-m-d H:i:s.u e'), " | ", $unser[1]->format('Y-m-d H:i:s.u e'), "\n";
$exported = eval('return ' . var_export($b, true) . ';');
echo "set_state: ", get_class($exported), " ", $exported->format('Y-m-d H:i:s.u e'), "\n";
