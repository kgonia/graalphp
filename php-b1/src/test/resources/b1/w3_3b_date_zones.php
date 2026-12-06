<?php
// strftime()/gmstrftime() (deprecated since PHP 8.1: the engine's deprecation, then glibc's C-locale strftime as the
// reference php-cli runs it, flags, widths, E/O modifiers and unknown conversions included) and the timezone
// database's lists (W3-3b): timezone_identifiers_list() by group and country, timezone_abbreviations_list(),
// timezone_name_from_abbr(), timezone_version_get().
date_default_timezone_set('Europe/Warsaw');
echo strftime('%Y-%m-%d %H:%M:%S %Z', 1720000000), "\n";
echo gmstrftime('%Y-%m-%d %H:%M:%S %Z', 1720000000), "\n";
var_dump(strftime(''));
error_reporting(22527);
$specs = str_split('aAbBcCdDeFgGhHIjklmMnpPrRsStTuUVwWxXyYzZ%');
foreach (['Europe/Warsaw', 'America/New_York', 'Asia/Kolkata', 'UTC'] as $zone) {
    date_default_timezone_set($zone);
    foreach ([1720000000, -1000000000, 1704067200, 1735603200, 253402300799, -62135596800, 1711846800] as $t) {
        $local = [];
        $gm = [];
        foreach ($specs as $c) {
            $local[] = strftime('%' . $c, $t);
            $gm[] = gmstrftime('%' . $c, $t);
        }
        echo $zone, ' ', $t, ' ', json_encode($local), "\n", json_encode($gm), "\n";
    }
}
date_default_timezone_set('Europe/Warsaw');
$flags = [];
foreach (str_split('aAbBcCdDeFgGhHIjklmMnpPrRsStTuUVwWxXyYzZ%') as $c) {
    foreach (['E', 'O', '#', '^', '-', '_', '0', '3', '_3', '-3', '03', '12', '#3'] as $m) {
        $flags[] = '%' . $m . $c . '=' . strftime('%' . $m . $c, 1720000000);
    }
}
echo implode("\n", $flags), "\n";
foreach (['%', 'abc%', '%%%', '%E', '%O', '%5', '%_', '%5_d', '%^q', '%#q', '%^5Eq', '%+Y', "a\0b%d", '%0_5d',
             '%_05d', '%^#a', '%10s', '%015s', '%_10z', '%05z', '%-z'] as $f) {
    echo json_encode($f), ' ', var_export(strftime($f, 1720000000), true), ' ',
        var_export(strftime($f, -1000000000), true), "\n";
}
var_dump(strlen(strftime(str_repeat('x', 4095), 0)), strftime(str_repeat('x', 4096), 0), strlen(strftime('%4094d', 0)),
    strftime('%4096d', 0), strftime('%99999999999d', 0));
error_reporting(E_ALL);
try { strftime([]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }

echo "-- timezone_identifiers_list\n";
foreach ([2047, 1, 2, 4, 8, 16, 32, 64, 128, 256, 512, 1024, 4095, 0, 3, 129, 2048, 6000, -1] as $g) {
    $l = timezone_identifiers_list($g);
    echo $g, ' ', count($l), ' ', implode(',', array_slice($l, 0, 3)), ' ', implode(',', array_slice($l, -3)), "\n";
}
echo md5(implode(',', timezone_identifiers_list())), ' ', md5(implode(',', timezone_identifiers_list(4095))), "\n";
foreach (['PL', 'US', 'GB', 'IN', 'AQ', 'us', '??', 'XX'] as $cc) {
    echo $cc, ' ', json_encode(timezone_identifiers_list(4096, $cc)), "\n";
}
echo json_encode(timezone_identifiers_list(1, 'PL')), "\n";
try { timezone_identifiers_list(4096); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { timezone_identifiers_list(4096, 'USA'); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { timezone_identifiers_list('all'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }

echo "-- timezone_abbreviations_list\n";
$a = timezone_abbreviations_list();
echo count($a), ' ', json_encode($a['cest']), ' ', json_encode($a['z']), ' ', json_encode($a['utc']), "\n";
echo json_encode(array_slice(array_keys($a), 0, 12)), ' ', md5(json_encode($a)), "\n";
var_dump($a['est'][0]);

echo "-- timezone_name_from_abbr\n";
foreach ([['EST'], ['est'], ['CEST'], ['UTC'], ['gmt'], ['foo'], ['', 3600, 0], ['', 7200, 1], ['', 3600, 1],
             ['EST', -18000], ['EST', 36000], ['ist', 19800], ['z'], ['a'], ['', -14400, 0], ['xyz', -18000, 0],
             ['', 1, 0], ['bst', -1, 1], ['CET', 7200, 1], ['', 19800, 0], ['', 20700, 0]] as $args) {
    echo json_encode($args), ' ', var_export(call_user_func_array('timezone_name_from_abbr', $args), true), "\n";
}
var_dump(timezone_version_get());

echo "-- the database's own transitions (PHP's timezonedb, not the JDK's tzdb)\n";
foreach ([['America/Edmonton', 1793520000], ['America/Winnipeg', 1793516400], ['Africa/Casablanca', 1789866000],
             ['Africa/Accra', -1640995200], ['Europe/Amsterdam', -1000000000], ['Asia/Tehran', 296512200],
             ['America/Bogota', 704782800], ['Europe/Warsaw', 5680281600], ['Asia/Gaza', 3786825600],
             ['Europe/Dublin', 4102444800], ['Australia/Lord_Howe', 1743868800], ['America/Nuuk', 4110000000],
             ['CST6CDT', PHP_INT_MAX], ['America/Chicago', PHP_INT_MAX], ['UTC', PHP_INT_MAX]] as $case) {
    date_default_timezone_set($case[0]);
    $f = 'Y-m-d H:i:s T P I';
    echo $case[0], ' ', date($f, $case[1] - 7200), ' | ', date($f, $case[1] - 1), ' | ', date($f, $case[1]), ' | ',
        mktime(2, 30, 0, 3, 28, 2150), ' ', mktime(1, 30, 0, 10, 31, 2150), ' ', strtotime('2026-12-01 12:00'), ' ',
        json_encode(localtime(4102444800, true)), "\n";
}
