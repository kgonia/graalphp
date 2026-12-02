<?php
// ext/date on Truffle PHP's prelude: a NUL byte in the default timezone's id (kept up to the NUL); the abbreviation
// UTC (timezone_type 2, any casing but "UTC") through DateTime and DateTimeZone; a NUL byte in a DateTimeZone's
// name (Z_PARAM_PATH); DateInterval's bad-format exception and date_interval_format; listIdentifiers()'s arguments.
function show($e) {
    echo get_class($e), ": ", str_replace("\0", '\0', $e->getMessage()), "\n";
}

var_dump(date_default_timezone_set("UTC\0abc"));
var_dump(date_default_timezone_get());
echo date("Y-m-d e", 0), "\n";
var_dump(date_default_timezone_set("Europe/Warsaw\0"));
var_dump(date_default_timezone_get());
echo date("Y-m-d H:i e", 0), "\n";
date_default_timezone_set('UTC');

$d = new DateTime('2020-01-01 00:00', new DateTimeZone('utc'));
echo serialize($d), "\n";
$d2 = new DateTime('2020-01-01 00:00 utc');
echo serialize($d2), "\n";
var_dump($d2->getTimezone()->getName(), $d->getTimezone()->getName(), (new DateTimeZone('Utc'))->getName());
echo serialize(new DateTimeImmutable('2020-01-01 00:00', new DateTimeZone('UTC'))), "\n";
echo serialize(new DateTimeImmutable('2020-01-01 00:00', new DateTimeZone('est'))), "\n";
echo serialize(new DateTimeImmutable('2020-01-01 00:00', new DateTimeZone('EST'))), "\n";
echo serialize((new DateTime('2020-01-01', new DateTimeZone('Europe/Warsaw')))->setTimezone(new DateTimeZone('utc'))), "\n";
echo serialize(DateTimeImmutable::createFromMutable($d)), "\n";
echo serialize(DateTime::createFromFormat('Y-m-d H:i:s', '2020-02-02 10:11:12', new DateTimeZone('utc'))), "\n";
echo (new DateTime('2020-01-01', new DateTimeZone('utc')))->format('e T P O'), "\n";
var_dump(timezone_name_get(timezone_open('utc')));
var_dump($d->diff(new DateTime('2020-01-02 00:00', new DateTimeZone('UTC')))->days);

foreach (["UTC\0x", "Europe/Warsaw\0", "\0"] as $name) {
    try {
        new DateTimeZone($name);
        echo "ok\n";
    } catch (Throwable $e) {
        show($e);
    }
}
try { var_dump(timezone_open("UTC\0x")); } catch (Throwable $e) { show($e); }

foreach (['P', 'Px', 'PT', 'P1Y2', ''] as $s) {
    try {
        new DateInterval($s);
        echo "ok $s\n";
    } catch (Throwable $e) {
        show($e);
    }
}
$i = new DateInterval('P4Y5M6DT7H8M9S');
var_dump($i->format('%Y %y %M %m %D %d %H %h %I %i %S %s %a %R %r %% %'));
var_dump($i->format('%'));
var_dump($i->format('abc%'));
var_dump($i->format('%Y-%x-%'));
var_dump($i->format(''));
var_dump((new DateInterval('P123Y'))->format('%Y|%y'));
var_dump((new DateInterval('PT0S'))->format('%Y|%M|%D|%H|%I|%S|%F|%f'));
$diff = (new DateTime('2020-01-01'))->diff(new DateTime('2019-12-25'));
var_dump($diff->format('%a %R %r %d'));

var_dump(count(DateTimeZone::listIdentifiers()));
var_dump(DateTimeZone::listIdentifiers(DateTimeZone::EUROPE) === timezone_identifiers_list(DateTimeZone::EUROPE));
var_dump(count(DateTimeZone::listIdentifiers(DateTimeZone::ALL_WITH_BC)));
var_dump(DateTimeZone::listIdentifiers(DateTimeZone::PER_COUNTRY, 'PL'));
var_dump(DateTimeZone::listIdentifiers(DateTimeZone::UTC));
var_dump(DateTimeZone::listIdentifiers(DateTimeZone::PER_COUNTRY, 'XX'));
var_dump(count(DateTimeZone::listIdentifiers(12345)));
try { DateTimeZone::listIdentifiers(DateTimeZone::PER_COUNTRY); } catch (Throwable $e) { show($e); }
try { DateTimeZone::listIdentifiers(DateTimeZone::PER_COUNTRY, 'POL'); } catch (Throwable $e) { show($e); }
