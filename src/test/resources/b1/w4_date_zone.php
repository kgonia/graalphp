<?php
date_default_timezone_set('UTC');

echo "=== DateTimeZone Constants, Methods, Transitions & Location ===\n";
var_dump([
    DateTimeZone::AFRICA, DateTimeZone::AMERICA, DateTimeZone::ANTARCTICA, DateTimeZone::ARCTIC,
    DateTimeZone::ASIA, DateTimeZone::ATLANTIC, DateTimeZone::AUSTRALIA, DateTimeZone::EUROPE,
    DateTimeZone::INDIAN, DateTimeZone::PACIFIC, DateTimeZone::UTC, DateTimeZone::ALL,
    DateTimeZone::ALL_WITH_BC, DateTimeZone::PER_COUNTRY
]);

$tzW = new DateTimeZone('Europe/Warsaw');
$tzO = new DateTimeZone('+02:30');
$tzA = new DateTimeZone('CEST');
var_dump(
    $tzW->getName(),
    $tzO->getName(),
    $tzA->getName(),
    $tzW->getOffset(new DateTimeImmutable('2024-01-15 00:00:00 UTC')),
    $tzW->getOffset(new DateTimeImmutable('2024-07-15 00:00:00 UTC')),
    $tzO->getOffset(new DateTimeImmutable('2024-01-15 00:00:00 UTC'))
);
var_dump($tzW->getLocation(), $tzO->getLocation(), $tzA->getLocation());
var_dump(
    $tzW->getTransitions(1711800000, 1730000000),
    $tzW->getTransitions(1711846800, 1711846800),
    $tzW->getTransitions(1711846900, 1711846800),
    $tzW->getTransitions(gmmktime(0, 0, 0, 1, 1, 2050), gmmktime(0, 0, 0, 1, 1, 2051)),
    $tzO->getTransitions(),
    $tzA->getTransitions()
);
$abbrs = DateTimeZone::listAbbreviations();
var_dump(count($abbrs), $abbrs['utc'][0], DateTimeZone::listIdentifiers(DateTimeZone::PER_COUNTRY, 'PL'));
var_dump(
    $tzW == new DateTimeZone('Europe/Warsaw'),
    $tzW == new DateTimeZone('Europe/Berlin'),
    $tzW < new DateTimeZone('Europe/Berlin'),
    $tzW <=> new DateTimeZone('Europe/Berlin'),
    $tzO == new DateTimeZone('+02:30'),
    $tzA == new DateTimeZone('cest')
);
try {
    var_dump($tzW == $tzO);
} catch (DateException $e) {
    echo get_class($e), ": ", $e->getMessage(), "\n";
}
$tzClone = clone $tzW;
echo "tz clone: ", $tzClone->getName(), " | ser: ", serialize($tzW), "\n";
echo "tz unserialize: ", unserialize(serialize($tzO))->getName(), "\n";

class CustomZone extends DateTimeZone { public string $note = 'warsaw'; }
$cz = new CustomZone('Europe/Warsaw');
echo "subzone: ", get_class($cz), " ", $cz->getName(), " ", $cz->note, "\n";
