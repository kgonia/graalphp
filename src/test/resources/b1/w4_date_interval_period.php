<?php
date_default_timezone_set('UTC');

echo "=== DateInterval Construct, Properties, createFromDateString & Format ===\n";
$i1 = new DateInterval('P1Y2M3W4DT5H6M7S');
$i2 = new DateInterval('P0002-03-04T05:06:07');
echo "i1: ", $i1->format('%R %Y-%M-%D %H:%I:%S.%F (%a)'), "\n";
echo "i2: ", $i2->format('%R %Y-%M-%D %H:%I:%S'), "\n";
var_dump(isset($i1->d), isset($i1->days), isset($i1->from_string), property_exists($i1, 'y'), property_exists($i1, 'from_string'));

$i1->y += 3;
$i1->d++;
$i1->f = 0.375;
$i1->invert = 1;
unset($i1->m);
echo "i1 mutated: ", $i1->format('%R %y-%m-%d %h:%i:%s.%F'), "\n";
var_dump($i1, get_object_vars($i1));

$ifs = DateInterval::createFromDateString('2 years -3 days +4 hours');
echo "ifs props: y={$ifs->y} d={$ifs->d} h={$ifs->h}\n";
var_dump($ifs, get_object_vars($ifs));
$ifsUn = unserialize(serialize($ifs));
echo "ifs unserialized: d={$ifsUn->d} h={$ifsUn->h} ser=", serialize($ifsUn), "\n";
$iExp = eval('return ' . var_export($i2, true) . ';');
echo "i2 set_state: ", $iExp->format('%Y-%M-%D %H:%I:%S'), "\n";

echo "=== DatePeriod Constructors, ISO8601, Flags & Iteration ===\n";
$p1 = new DatePeriod(
    new DateTimeImmutable('2024-01-01 00:00:00 UTC'),
    new DateInterval('P2D'),
    new DateTimeImmutable('2024-01-05 00:00:00 UTC'),
    DatePeriod::EXCLUDE_START_DATE | DatePeriod::INCLUDE_END_DATE
);
var_dump($p1->include_start_date, $p1->include_end_date, $p1->getRecurrences(), $p1->getDateInterval()->d);
foreach ($p1 as $k => $v) {
    echo "p1[$k] = ", get_class($v), " ", $v->format('Y-m-d'), "\n";
}

$p2 = DatePeriod::createFromISO8601String('R3/2024-06-01T12:00:00Z/P10D');
echo "p2 rec=", $p2->getRecurrences(), " propRec=", $p2->recurrences, "\n";
$pairs = [];
foreach ($p2 as $i => $dOuter) {
    foreach ($p2 as $j => $dInner) {
        if ($i === 1 && $j === 2) {
            $pairs[] = $dOuter->format('m-d') . '/' . $dInner->format('m-d');
        }
    }
}
echo "nested foreach: ", implode(',', $pairs), "\n";

$p3 = DatePeriod::createFromISO8601String('2024-01-01T00:00:00Z/P1M/2024-04-01T00:00:00Z');
echo "p3 count=", iterator_count($p3), " end=", $p3->getEndDate()->format('Y-m-d'), "\n";

$pDep = new DatePeriod('R2/2024-01-01T00:00:00Z/P1D');
echo "pDep count=", count(iterator_to_array($pDep)), "\n";

$it = $p2->getIterator();
echo "iterator: ", get_class($it), "\n";
$p2Ser = unserialize(serialize($p2));
echo "p2 unserialized count=", iterator_count($p2Ser), " rec=", $p2Ser->getRecurrences(), "\n";
$p2Clone = clone $p2;
var_dump($p2 == $p2Clone);
