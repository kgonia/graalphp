<?php
// timelib's parser (W3-3b): strtotime() over its formats and relative expressions against fixed bases in zones with
// DST (the brief's 'first day of', 'next monday', '+1 week 2 days', '@ts', zones in the string, invalid input),
// date_parse()'s parts, warnings and errors at their positions, date_parse_from_format()'s format characters.
$inputs = ['now', 'today', 'tomorrow', 'yesterday', 'midnight', 'noon', 'tomorrow noon', '2024-01-15',
    '2024-01-15 10:30:00', '2024-01-15T10:30:00Z', '2024-01-15T10:30:00+02:00', '2024-01-15 10:30:00.5', '@1700000000',
    '@-5', '@1.5', '@-1.25', '+1 day', '+1 week 2 days', '-3 months', '+1 year -2 months', '1 year ago 2 days',
    '3 days ago', 'next monday', 'last friday', 'monday next week', 'saturday this week', 'sunday this week',
    'next sat', 'sat', 'Monday 8am', 'next monday 10:00', '10:00 next monday', 'first day of next month',
    'last day of this month', 'last day of february', 'first day of', 'first monday of january 2025',
    'last sunday of march 2024', 'third wednesday of 2024-05', 'last day of next month noon', '+2 weekdays',
    '-3 weekdays', '+5 weekdays', '1 fortnight', 'eighth day', 'twelfth month', 'next year', 'last week',
    'this week', 'next week', '10am', '10:30pm', '12am', '12:15 a.m.', 'back of 7pm', 'front of 7', 'midnight +1 hour',
    '+1 hour +30 minutes', '+90 minutes', '1 hour ago', '+500 ms', '+1 usec', '+1 msec',
    '1 January 2024', 'Jan 1 2024', 'January 1st, 2024 5pm', 'May', 'May 2024', '2024 May', '12 May', 'May 12',
    'June 2008', 'II', 'XII 2024', '1/2/2024', '1/2', '2024/01/02', '15.01.2024', '15-01-2024', '1.5.24',
    '5.1.2024 10:00', '2024-1-5', '24-1-5', 'Mon, 15 Jan 2024 10:30:00 +0000', 'Mon, 15 Jan 2024 10:30:00 GMT',
    'Sat, 13 Mar 2010 00:00:00 +0100', '2010-03-13 00:00:00 CET', '2010-03-13T00:00:00.123456Z',
    '2024-01-15 10:30 Europe/London', '2024-01-15 10:30 America/New_York', '2024-01-15 10:30 EST',
    '2024-07-15 10:30 EDT', '2024-01-15 10:30 PST', '2024-01-15 10:30 (UTC)', '2024-01-15 10:30 GMT+2',
    '2024W03', '2024-W03-2', '2024.123', '2024-123', '20240115', '20240115T103000', '10/Oct/2000:13:55:36 -0700',
    'T10:30', 't1030', '1030', '103000', '0000-00-00', '0000-00-00 00:00:00', '1970-01-01 00:00:00 UTC',
    '9999-12-31 23:59:59', '-0001-01-01', '+10000-01-01', '2024-03-31 02:30:00', '2024-10-27 02:30:00',
    '2024-03-10 02:30:00', '2024-11-03 01:30:00', "2024-01-15\t10:30", '  2024-01-15  ', '@1700000000 +1 day',
    '2024-01-15 +1 day', 'UTC', 'utc', 'Europe/Warsaw', 'GMT+2',
    // invalid: false from strtotime, errors from date_parse
    '', ' ', 'garbage', '2024-02-30', '25:00', '2024-01-15 25:61:61', '2024-01-15 10:30:00 +01:00 +02:00 +03:00',
    '10:30 11:30', '2024-01-01 2024-01-02', '1e5', 'next', '+', 'Mars/Olympus', '@', '@1.', 'tomorrow tomorrow',
    "2024-01-15\0", '+99999999999999999999 days', '99999999999999999999'];
foreach (['America/New_York' => 1710000000, 'Europe/Warsaw' => 1711846000, 'Asia/Kolkata' => 1720000000] as $zone => $base) {
    date_default_timezone_set($zone);
    echo "-- strtotime in $zone at $base\n";
    foreach ($inputs as $in) {
        $r = strtotime($in, $base);
        echo json_encode($in), ' ', var_export($r, true), $r === false ? '' : ' ' . date('Y-m-d H:i:s T', $r), "\n";
    }
}
var_dump(strtotime('2024-01-15 10:30') === strtotime('2024-01-15 10:30', null), is_int(strtotime('now')));
echo "-- date_parse\n";
foreach ($inputs as $in) {
    echo json_encode($in), ' ', json_encode(date_parse($in)), "\n";
}
var_dump(date_parse('2006-12-12 10:00:00.5 +1 week +1 hour'));
echo "-- date_parse_from_format\n";
$formats = [['Y-m-d', '2024-01-15'], ['Y-m-d H:i:s', '2024-01-15 10:30:45'], ['d/m/Y', '15/01/2024'],
    ['!d/m/Y', '15/01/2024'], ['Y-m-d|', '2024-01-15'], ['U', '1700000000'], ['U.u', '1700000000.123456'],
    ['D, d M Y H:i:s O', 'Mon, 15 Jan 2024 10:30:00 +0100'], ['Y-m-d H:i:s T', '2024-01-15 10:30:00 EST'],
    ['Y-m-d e', '2024-01-15 Europe/Warsaw'], ['Y-m-d', '2024-02-30'], ['Y-m-d', '2024-1-5'], ['H:i', '25:61'],
    ['Y-m-d', 'garbage'], ['Y-m-d', '2024-01-15 extra'], ['Y-m-d+', '2024-01-15 extra'], ['Y-m-d H:i', '2024-01-15'],
    ['z Y', '45 2024'], ['Y z', '2024 45'], ['g:i A', '3:05 PM'], ['g:i a', '12:00 am'], ['h:i A', '13:00 PM'],
    ['A g', 'PM 3'], ['Y-m-d \\T H', '2024-01-15 T 10'], ['Y#m#d', '2024/01;15'], ['Y?m?d', '2024x01y15'],
    ['Y-m-d *', '2024-01-15 garbage'], ['y-m-d', '24-01-15'], ['y-m-d', '70-01-01'], ['j.n.Y', '5.1.2024'],
    ['l jS F Y', 'Monday 15th January 2024'], ['D', 'Mon'], ['F', 'Jan'], ['M', 'January'],
    ['Y-m-d v', '2024-01-15 123'], ['Y-m-d u', '2024-01-15 12'], ['G:i:s', '9:05:07'], ['X-m-d', '+12024-01-15'],
    ['x-m-d', '-0044-03-15'], ['Y-m-d P', '2024-01-15 +05:30'], ['Y-m-d p', '2024-01-15 Z'], ['', ''], ['Y', ''],
    ['', 'x'], ['\\', 'x'], ['Y\\', '2024'], ['Y-m-d H:i:s.u', '2024-01-15 10:30:45.5'], ['Y-m-d (T)', '2024-01-15 (UTC)'],
    ['S', 'th'], ['d S', '01 st'], ['H', '24'], ['i', '5'], ['s', '60'], ['Y-m-d', "2024-01-15\n"], ['Y!', '2024']];
foreach ($formats as $pair) {
    echo json_encode($pair), ' ', json_encode(date_parse_from_format($pair[0], $pair[1])), "\n";
}
try { date_parse_from_format('Y', "20\x0024"); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { date_parse([]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { strtotime('now', 'later'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
