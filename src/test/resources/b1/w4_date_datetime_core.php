<?php
date_default_timezone_set('UTC');

echo "=== Constants & Interface ===\n";
$rfc7231Ok = DateTimeInterface::RFC7231 === constant('DATE_RFC7231');
var_dump(
    interface_exists('DateTimeInterface'),
    class_exists('DateTime'),
    class_exists('DateTimeImmutable'),
    DateTimeInterface::ATOM === DATE_ATOM,
    DateTimeInterface::COOKIE === DATE_COOKIE,
    DateTimeInterface::ISO8601 === DATE_ISO8601,
    DateTimeInterface::ISO8601_EXPANDED === DATE_ISO8601_EXPANDED,
    DateTimeInterface::RFC822 === DATE_RFC822,
    DateTimeInterface::RFC850 === DATE_RFC850,
    DateTimeInterface::RFC1036 === DATE_RFC1036,
    DateTimeInterface::RFC1123 === DATE_RFC1123,
    $rfc7231Ok,
    DateTimeInterface::RFC2822 === DATE_RFC2822,
    DateTimeInterface::RFC3339 === DATE_RFC3339,
    DateTimeInterface::RFC3339_EXTENDED === DATE_RFC3339_EXTENDED,
    DateTimeInterface::RSS === DATE_RSS,
    DateTimeInterface::W3C === DATE_W3C,
    DateTime::ATOM === DateTimeImmutable::RFC3339
);

echo "=== Construct, Format, Getters & Setters ===\n";
$dt = new DateTime('2024-03-15 10:20:30.123456', new DateTimeZone('Europe/Warsaw'));
var_dump(
    $dt instanceof DateTimeInterface,
    $dt->format(DateTimeInterface::RFC3339_EXTENDED),
    $dt->format('Y-m-d H:i:s.u e T P O Z'),
    $dt->getTimestamp(),
    $dt->getMicrosecond(),
    $dt->getOffset(),
    $dt->getTimezone()->getName()
);

$dt->setDate(2024, 7, 20)->setTime(14, 5, 9, 654321);
echo "after setDate/setTime: ", $dt->format('Y-m-d H:i:s.u T P'), "\n";
$dt->setISODate(2024, 1, 1);
echo "after setISODate(2024,1,1): ", $dt->format('Y-m-d H:i:s.u'), "\n";
$dt->setISODate(2024, 53, 7);
echo "after setISODate(2024,53,7): ", $dt->format('Y-m-d'), "\n";
$dt->setISODate(2024, 0, 1);
echo "after setISODate(2024,0,1): ", $dt->format('Y-m-d'), "\n";
$dt->setMicrosecond(42);
var_dump($dt->getMicrosecond(), $dt->format('u'));
$dt->setTimestamp(1700000000);
var_dump($dt->getTimestamp(), $dt->getMicrosecond(), $dt->format('Y-m-d H:i:s.u e'));
$dt->setTimezone(new DateTimeZone('America/New_York'));
echo "NY: ", $dt->format('Y-m-d H:i:s P e'), "\n";

echo "=== DateTimeImmutable Mutators Do Not Mutate \$this ===\n";
$imm0 = new DateTimeImmutable('2024-03-31 00:30:00.500000', new DateTimeZone('Europe/Warsaw'));
$imm1 = $imm0->modify('+2 hours');
$imm2 = $imm0->add(new DateInterval('PT2H'));
$imm3 = $imm2->sub(new DateInterval('PT1H'));
$imm4 = $imm0->setDate(2025, 1, 2)->setTime(3, 4, 0, 999);
$imm5 = $imm0->setISODate(2025, 2)->setMicrosecond(777);
$imm6 = $imm0->setTimestamp(0)->setTimezone(new DateTimeZone('UTC'));
echo "imm0: ", $imm0->format('Y-m-d H:i:s.u P'), "\n";
echo "imm1 (+2h across DST): ", $imm1->format('Y-m-d H:i:s.u P'), "\n";
echo "imm2 (add PT2H): ", $imm2->format('Y-m-d H:i:s.u P'), "\n";
echo "imm3 (sub PT1H): ", $imm3->format('Y-m-d H:i:s.u P'), "\n";
echo "imm4: ", $imm4->format('Y-m-d H:i:s.u'), "\n";
echo "imm5: ", $imm5->format('Y-m-d H:i:s.u'), "\n";
echo "imm6: ", $imm6->format('Y-m-d H:i:s.u e'), "\n";

// Discarded mutator on DateTimeImmutable triggers PHP 8.5 NoDiscard warning
$imm0->setMicrosecond(123);
