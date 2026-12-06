<?php
// Writes PHP's timezone data (timelib's) for the shared builtin core's core/DateZones.java: timelib's abbreviation
// table, the identifiers of its database with their flags, and every identifier's local time types, transitions and
// the rule its transitions follow after the last one listed. Run in the reference container:
//   php tools/tz-tables.php php-core/src/main/resources/pl/codeloom/php/core/tz-tables.txt
// Output lines:
//   version <timezone_version_get()>
//   abbr <lower-case abbreviation> <dst 0|1> <offset seconds> <identifier or ->
//                                      timelib_timezone_lookup (timezonemap.h), every entry in its order
//   fallback <offset seconds> <dst 0|1> <identifier>
//                                      timelib_timezone_fallbackmap: what an unknown abbreviation finds by offset
//   id <identifier> <listed 0|1> <country code>
//                                      the database's index in its order (ALL_WITH_BC): whether listIdentifiers()
//                                      lists it (not only for backwards compatibility) and its location's country
//   zone <identifier> <types> <transitions> [<rule>]   one per identifier, or
//   zone <identifier> =<earlier identifier>            the same data as an earlier one
// <types> is <offset>:<dst>:<abbr>[,...]: timelib's ttinfo, the first one in effect before the first transition.
// <transitions> is <timestamp>:<type>[,<seconds since the previous>:<type>...], or - for none. <rule>, present when
// the zone keeps changing between two types after its listed transitions, is
// <from>:<dst type>:<std type>:<month>.<week>.<weekday>/<seconds>:<month>.<week>.<weekday>/<seconds>:<abbr>: from
// <from> on, every year has the transitions of a POSIX TZ rule (timelib_get_transitions_for_year): to <dst type> on
// the <week>th (5: last) <weekday> of <month> at <seconds> of local standard time, back to <std type> on the second
// date at local DST time. The rule is checked against PHP's own transitions for 400 years, a whole Gregorian cycle.
// <abbr> is the zone's first abbreviation, what a moment no transition follows reads (offset 0; the transitions
// overflow near PHP_INT_MAX, where it is read).
const CYCLE = 400;

/** The transitions of a rule in a year, as timelib_get_transitions_for_year: [timestamp, type] ordered by time. */
function rule_year(array $rule, array $types, int $year): array
{
    $begin = rule_date($rule['dst'], $year) - $types[$rule['std']][0];
    $end = rule_date($rule['back'], $year) - $types[$rule['dsttype']][0];
    return $begin < $end ? [[$begin, $rule['dsttype']], [$end, $rule['std']]]
        : [[$end, $rule['std']], [$begin, $rule['dsttype']]];
}

/** calc_transition for an M<month>.<week>.<weekday>/<seconds> date: its local time, as seconds since the epoch. */
function rule_date(array $date, int $year): int
{
    [$month, $week, $weekday, $seconds] = $date;
    $first = (int) gmdate('w', gmmktime(0, 0, 0, $month, 1, $year));
    $day = 1 + (($weekday - $first + 7) % 7) + ($week - 1) * 7;
    $length = (int) gmdate('t', gmmktime(0, 0, 0, $month, 1, $year));
    while ($day > $length) {
        $day -= 7;
    }
    return gmmktime(0, 0, 0, $month, $day, $year) + $seconds;
}

/** The M<month>.<week>.<weekday>/<seconds> dates that put a transition at a local time, nearest day first. */
function rule_candidates(int $local): array
{
    $out = [];
    foreach ([0, -1, 1, -2, 2, -3, 3, -4, 4, -5, 5, -6, 6, -7, 7] as $shift) {
        $day = intdiv($local - ($local % 86400 + 86400) % 86400, 86400) - $shift;
        $seconds = $local - $day * 86400;
        $t = $day * 86400;
        $month = (int) gmdate('n', $t);
        $dom = (int) gmdate('j', $t);
        $weekday = (int) gmdate('w', $t);
        $weeks = [intdiv($dom - 1, 7) + 1];
        if ($dom + 7 > (int) gmdate('t', $t)) {
            $weeks[] = 5;
        }
        foreach (array_unique($weeks) as $week) {
            $out[] = [$month, $week, $weekday, $seconds];
        }
    }
    return $out;
}

/** PHP's transitions in [from, to) as [timestamp, "offset:dst:abbr"]. */
function transitions(DateTimeZone $zone, int $from, int $to): array
{
    $out = [];
    foreach ($zone->getTransitions($from, $to) as $i => $t) {
        if ($i > 0 && $t['ts'] < $to) {
            $out[] = [$t['ts'], $t['offset'] . ':' . ($t['isdst'] ? 1 : 0) . ':' . $t['abbr']];
        }
    }
    return $out;
}

/**
 * The rule that gives PHP's transitions from the start of a year on, or null: checked for a whole cycle from the year
 * before (a moment early in the year finds its period's start there).
 */
function find_rule(DateTimeZone $zone, int $year, array &$types, array &$index): ?array
{
    $first = $year - 1;
    $want = transitions($zone, gmmktime(0, 0, 0, 1, 1, $first), gmmktime(0, 0, 0, 1, 1, $first + CYCLE));
    if (count($want) !== 2 * CYCLE) {
        return null;
    }
    $type = function (string $value) use (&$types, &$index): int {
        if (!isset($index[$value])) {
            $index[$value] = count($types);
            $types[] = array_merge([(int) explode(':', $value)[0]], [$value]);
        }
        return $index[$value];
    };
    [$a, $b] = [$want[0], $want[1]];
    $dstA = explode(':', $a[1])[1] === '1';
    if ($dstA === (explode(':', $b[1])[1] === '1')) {
        return null;
    }
    // the first transition of the year enters DST (from standard time) or leaves it (from DST)
    [$toDst, $toStd] = $dstA ? [$a, $b] : [$b, $a];
    $dstType = $type($toDst[1]);
    $stdType = $type($toStd[1]);
    $stdOffset = $types[$stdType][0];
    $dstOffset = $types[$dstType][0];
    foreach (rule_candidates($toDst[0] + $stdOffset) as $dst) {
        foreach (rule_candidates($toStd[0] + $dstOffset) as $back) {
            $rule = ['dst' => $dst, 'back' => $back, 'dsttype' => $dstType, 'std' => $stdType];
            $ok = true;
            for ($y = $first, $k = 0; $ok && $y < $first + CYCLE; $y++) {
                foreach (rule_year($rule, $types, $y) as [$ts, $t]) {
                    $ok = $ok && $want[$k][0] === $ts && $want[$k][1] === $types[$t][1];
                    $k++;
                }
            }
            if ($ok) {
                $rule['from'] = gmmktime(0, 0, 0, 1, 1, $year);
                return $rule;
            }
        }
    }
    return null;
}

$out = ['version ' . timezone_version_get()];
foreach (DateTimeZone::listAbbreviations() as $abbr => $entries) {
    foreach ($entries as $entry) {
        $out[] = sprintf('abbr %s %d %d %s', $abbr, $entry['dst'] ? 1 : 0, $entry['offset'], $entry['timezone_id'] ?? '-');
    }
}
// the fallback map's offsets are whole quarter hours
for ($offset = -14 * 3600; $offset <= 14 * 3600; $offset += 900) {
    foreach ([0, 1] as $dst) {
        $id = timezone_name_from_abbr('', $offset, $dst);
        if ($id !== false) {
            $out[] = "fallback $offset $dst $id";
        }
    }
}
$listed = array_flip(DateTimeZone::listIdentifiers());
// a zone whose transitions continue past this year changes by a rule (timelib's POSIX string) by then
$horizon = 2110;
$zones = [];
$seen = [];
foreach (DateTimeZone::listIdentifiers(DateTimeZone::ALL_WITH_BC) as $id) {
    // the default zone's DateTime has an identifier zone even for a name that is also an abbreviation (CET, EST)
    date_default_timezone_set($id);
    $zone = (new DateTime('2000-01-01'))->getTimezone();
    $location = $zone->getLocation();
    $out[] = sprintf('id %s %d %s', $id, isset($listed[$id]) ? 1 : 0, $location['country_code']);
    $all = $zone->getTransitions(PHP_INT_MIN, gmmktime(0, 0, 0, 1, 1, $horizon + CYCLE));
    $types = [];
    $index = [];
    $first = $all[0]['offset'] . ':' . ($all[0]['isdst'] ? 1 : 0) . ':' . $all[0]['abbr'];
    $index[$first] = 0;
    $types[] = [$all[0]['offset'], $first];
    $rule = null;
    $until = PHP_INT_MAX;
    if (count($all) > 1 && end($all)['ts'] >= gmmktime(0, 0, 0, 1, 1, $horizon)) {
        foreach ([2027, 2038, 2088, $horizon] as $year) {
            $rule = find_rule($zone, $year, $types, $index);
            if ($rule !== null) {
                $until = $rule['from'];
                break;
            }
        }
        if ($rule === null) {
            fwrite(STDERR, "no rule for $id\n");
            exit(1);
        }
    }
    $list = [];
    $previous = null;
    foreach (array_slice($all, 1) as $t) {
        if ($t['ts'] >= $until) {
            break;
        }
        $value = $t['offset'] . ':' . ($t['isdst'] ? 1 : 0) . ':' . $t['abbr'];
        if (!isset($index[$value])) {
            $index[$value] = count($types);
            $types[] = [$t['offset'], $value];
        }
        $list[] = ($previous === null ? $t['ts'] : $t['ts'] - $previous) . ':' . $index[$value];
        $previous = $t['ts'];
    }
    $data = implode(',', array_column($types, 1)) . ' ' . ($list === [] ? '-' : implode(',', $list));
    if ($rule !== null) {
        $date = fn(array $d) => "$d[0].$d[1].$d[2]/$d[3]";
        $data .= " $rule[from]:$rule[dsttype]:$rule[std]:" . $date($rule['dst']) . ':' . $date($rule['back']) . ':'
            . date('T', PHP_INT_MAX);
    }
    $zones[] = "zone $id " . ($seen[$data] ?? $data);
    $seen[$data] ??= '=' . $id;
}
$out = array_merge($out, $zones);
file_put_contents($argv[1], implode("\n", $out) . "\n");
echo count($out), " lines, ", strlen(implode("\n", $out)), " bytes\n";
