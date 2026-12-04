<?php
date_default_timezone_set('UTC');

function show(Throwable $e): void {
    echo get_class($e), ': ', str_replace("\0", '\0', $e->getMessage()), "\n";
}

echo "=== Procedural Aliases ===\n";
$tz = timezone_open('Europe/Warsaw');
var_dump(timezone_name_get($tz), timezone_location_get($tz)['country_code']);
var_dump(count(timezone_transitions_get($tz, 1711800000, 1730000000)));

$m = date_create('2024-01-10 10:00:00', $tz);
$im = date_create_immutable('2024-01-10 10:00:00', $tz);
echo get_class($m), ' ', date_format($m, 'Y-m-d H:i P'), ' | ', get_class($im), "\n";
var_dump(
    timezone_offset_get($tz, $m),
    date_offset_get($m),
    date_timestamp_get($m),
    date_timezone_get($m)->getName()
);

date_date_set($m, 2024, 5, 20);
date_time_set($m, 15, 30, 45, 123456);
echo "date/time set: ", date_format($m, 'Y-m-d H:i:s.u P'), "\n";
date_isodate_set($m, 2024, 2, 3);
echo "isodate set: ", date_format($m, 'Y-m-d'), "\n";
date_timestamp_set($m, 1700000000);
date_timezone_set($m, timezone_open('UTC'));
echo "ts/tz set: ", date_format($m, 'Y-m-d H:i:s e'), "\n";

$iv = date_interval_create_from_date_string('3 days 4 hours');
echo "iv format: ", date_interval_format($iv, '%d days %h hours'), "\n";
date_add($m, $iv);
echo "after date_add: ", date_format($m, 'Y-m-d H:i:s'), "\n";
date_sub($m, new DateInterval('P1D'));
echo "after date_sub: ", date_format($m, 'Y-m-d H:i:s'), "\n";
date_modify($m, '+2 months');
echo "after date_modify: ", date_format($m, 'Y-m-d H:i:s'), "\n";
$df = date_diff($m, $im, true);
echo "date_diff: ", date_interval_format($df, '%R%a days'), "\n";

$cf1 = date_create_from_format('!Y-m-d', '2024-08-09', timezone_open('UTC'));
$cf2 = date_create_immutable_from_format('!Y-m-d', '2024-08-09', timezone_open('UTC'));
echo get_class($cf1), '=', date_format($cf1, 'Y-m-d'), ' ', get_class($cf2), '=', date_format($cf2, 'Y-m-d'), "\n";

echo "=== Procedural Failure & Warning Paths ===\n";
var_dump(date_create('not a valid date'));
var_dump(date_create_immutable('not a valid date'));
var_dump(is_array(date_get_last_errors()));
var_dump(date_create_from_format('Y-m-d', 'bad'));
var_dump(timezone_open('No/Such_Zone'));
var_dump(date_modify($m, 'bogus modifier'));
var_dump(date_interval_create_from_date_string('bogus interval'));
var_dump(date_interval_create_from_date_string('2024-01-01'));
date_sub($m, date_interval_create_from_date_string('next monday'));
try { date_modify($im, '+1 day'); } catch (Throwable $e) { show($e); }
try { date_add($im, new DateInterval('P1D')); } catch (Throwable $e) { show($e); }

echo "=== Invalid Serialization, Wakeup & Interval Comparison ===\n";
try { unserialize('O:8:"DateTime":0:{}'); } catch (Throwable $e) { show($e); }
try { unserialize('O:12:"DateTimeZone":0:{}'); } catch (Throwable $e) { show($e); }
try { unserialize('O:12:"DateInterval":2:{s:11:"from_string";b:1;s:11:"date_string";s:5:"bogus";}'); } catch (Throwable $e) { show($e); }
try { unserialize('O:10:"DatePeriod":0:{}'); } catch (Throwable $e) { show($e); }
echo "empty interval unserialize y=", unserialize('O:12:"DateInterval":0:{}')->y, "\n";
var_dump((new DateInterval('P1D')) == (new DateInterval('P1D')));
$wakeDt = new DateTime('2024-01-01');
try { $wakeDt->__wakeup(); } catch (Throwable $e) { show($e); }
