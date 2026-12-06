<?php
// ext/date's formatting and clocks (W3-3b): date()/gmdate() with every format character in zones with DST, half-
// and quarter-hour offsets and at their transitions, idate(), getdate(), localtime(), mktime()/gmmktime()'s
// overflow and two-digit years, checkdate()'s bounds, the default timezone (as given, invalid ids, per request),
// the clocks (types and relations only), parameter errors and an object's __toString as a format.
echo date_default_timezone_get(), "\n";
$format = 'd D j l N S w z | W o | F m M n t | L y Y x X | a A B g G h H i s u v | e I O P p T Z | c | r | U';
$zones = ['UTC', 'Europe/Warsaw', 'America/New_York', 'Asia/Kolkata', 'Australia/Lord_Howe', 'Asia/Kathmandu',
    'America/St_Johns', 'europe/london', 'US/Eastern'];
$stamps = [0, -1, 86399, -86401, 951782400, 1104537600, 1230768000, 1711846799, 1711846800, 1729990799,
    1729990800, 1710054000, 1730613600, 1735689599, -2208988800, -62135596800, 253402300799, 2147483648];
foreach ($zones as $zone) {
    var_dump(date_default_timezone_set($zone));
    echo date_default_timezone_get(), "\n";
    foreach ($stamps as $ts) {
        echo $ts, ' ', date($format, $ts), "\n";
        echo $ts, ' ', idate('Y', $ts), '-', idate('m', $ts), '-', idate('d', $ts), ' ', idate('H', $ts), ':',
            idate('i', $ts), ' z', idate('z', $ts), ' W', idate('W', $ts), ' o', idate('o', $ts), ' I', idate('I', $ts),
            ' Z', idate('Z', $ts), ' B', idate('B', $ts), ' t', idate('t', $ts), ' L', idate('L', $ts), ' U',
            idate('U', $ts), ' y', idate('y', $ts), ' N', idate('N', $ts), ' w', idate('w', $ts), ' g', idate('g', $ts),
            "\n";
    }
    echo json_encode(getdate(1720000000)), "\n", json_encode(localtime(1720000000)), "\n",
        json_encode(localtime(1720000000, true)), "\n";
    foreach ([[0, 0, 0, 1, 1, 2024], [25, 61, 61, 13, 32, 2024], [-1, -1, -1, 0, 0, 2024], [2, 30, 0, 3, 31, 2024],
                 [2, 30, 0, 10, 27, 2024], [1, 30, 0, 11, 3, 2024], [2, 30, 0, 3, 10, 2024], [0, 0, 0, 1, 1, 69],
                 [0, 0, 0, 1, 1, 70], [0, 0, 0, 1, 1, 100], [0, 0, 0, 1, 1, 101], [0, 0, 0, 2, 29, 2023],
                 [12, 0, 0, 1, 1, -1], [0, 0, 0, 120, 1, 2000], [0, 0, 0, -120, 1, 2000], [0, 0, 0, 1, 1000, 2000],
                 [100000, 0, 0, 1, 1, 2000]] as $a) {
        echo json_encode($a), ' ', call_user_func_array('mktime', $a), ' ', call_user_func_array('gmmktime', $a),
            "\n";
    }
}
echo "-- gmdate\n";
foreach ([0, 1720000000, -1000000000, 253402300799] as $ts) {
    echo gmdate($format, $ts), "\n";
}
echo gmdate('\\Y\\m\\d \\\\ \\'), '|', strlen(gmdate('\\', 0)), "\n";
var_dump(date(''), gmdate('', 5));

echo "-- the default timezone\n";
var_dump(date_default_timezone_set('Mars/Olympus'));
var_dump(date_default_timezone_set(''));
var_dump(date_default_timezone_set('+02:00'));
var_dump(date_default_timezone_set('UTC'), date_default_timezone_get());
var_dump(date_default_timezone_set('asia/TOKYO'), date_default_timezone_get(), date('e T P', 1720000000));
var_dump(date_default_timezone_set('CET'), date('e T I', 1720000000));
var_dump(date_default_timezone_set('Europe/Warsaw'));

echo "-- idate\n";
var_dump(idate(''), idate('YY'), idate('x', 0), idate('U', -1), idate('U', 4294967301), idate('y', -62198755200));

echo "-- checkdate\n";
foreach ([[2, 29, 2024], [2, 29, 2023], [2, 29, 1900], [2, 29, 2000], [12, 31, 32767], [1, 1, 32768], [1, 1, 0],
             [0, 1, 2000], [13, 1, 2000], [4, 31, 2000], [4, 30, 2000], [1, 0, 2000]] as $a) {
    echo json_encode($a), ' ', var_export(call_user_func_array('checkdate', $a), true), "\n";
}

echo "-- clocks\n";
$t = time();
$m = microtime();
$f = microtime(true);
$h = hrtime();
$n = hrtime(true);
$g = gettimeofday();
var_dump(is_int($t), $t > 1700000000, is_string($m), preg_match('/^0\.\d{6}00 \d+$/', $m), is_float($f),
    $f >= $t, count($h), is_int($h[0]), is_int($h[1]), $h[1] < 1000000000, is_int($n), $n >= $h[0],
    is_float(gettimeofday(true)), array_keys($g), is_int($g['minuteswest']), $g['dsttime'] === 0 || $g['dsttime'] === 1);
$now = date('Y');
var_dump($now >= 2024, date('U') >= $t, mktime(0) <= time() + 86400, strlen(date('c')));

echo "-- parameter errors\n";
try { date([]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { date('Y', 'x'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { mktime('hour'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { checkdate(1, 1); } catch (ArgumentCountError $e) { echo $e->getMessage(), "\n"; }
try { idate('Y', 1.5); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
echo date(null, 0), "\n";
echo strlen(date('Y', null)), "\n";
echo gmdate('Y-m-d', '86400'), ' ', gmdate('Y-m-d', 86400.0), ' ', gmdate('Y-m-d', true), "\n";

echo "-- an object's __toString as the format\n";
class DateFormatText
{
    private $format;

    public function __construct($format)
    {
        $this->format = $format;
    }

    public function __toString(): string
    {
        echo '[toString ', $this->format, ']';
        return $this->format;
    }

    public function __destruct()
    {
        echo '[destruct ', $this->format, ']';
    }
}
echo date(new DateFormatText('Y-m-d'), 0), "\n";
echo gmdate(new DateFormatText('H:i'), 3600), "\n";
var_dump(date_default_timezone_set(new DateFormatText('UTC')));
echo "done\n";
