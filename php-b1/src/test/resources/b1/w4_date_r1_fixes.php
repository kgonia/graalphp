<?php
date_default_timezone_set('UTC');

function r1Try(string $label, callable $fn): void {
    echo "-- $label --\n";
    try {
        $res = $fn();
        if ($res !== null) {
            var_dump($res);
        }
    } catch (Throwable $e) {
        echo get_class($e), ': ', $e->getMessage(), "\n";
    }
}

function r1Bump(&$x): void {
    $x++;
}

class R1MagicInterval extends DateInterval {
    public array $events = [];

    public function __get(string $k): mixed {
        $this->events[] = "get:$k";
        return 77;
    }

    public function __set(string $k, mixed $v): void {
        $this->events[] = "set:$k=$v";
    }
}

class R1SubDT extends DateTime {
    public $p;
    public string $tag = 't';
}

class R1SubPeriod extends DatePeriod {
}

echo "=== P0-1: DateInterval Virtual Write/Ref ===\n";
r1Try('ref y', function () {
    $i = new DateInterval('P1D');
    $r = &$i->y;
    $r = 9;
    return [$i->y, $r];
});
r1Try('bump d', function () {
    $i = new DateInterval('P1D');
    r1Bump($i->d);
    return $i->d;
});
r1Try('array ref m', function () {
    $i = new DateInterval('P1D');
    $a = [&$i->m];
    $a[0] = 4;
    return [$i->m, $a[0]];
});
r1Try('dim append y', function () {
    $i = new DateInterval('P1D');
    $i->y[] = 1;
    return null;
});
r1Try('dim key d', function () {
    $i = new DateInterval('P1D');
    $i->d['k'] = 1;
    return null;
});
r1Try('dim rw y', function () {
    $i = new DateInterval('P1D');
    $i->y['k'] += 1;
    return null;
});
r1Try('sort y', function () {
    $i = new DateInterval('P1D');
    sort($i->y);
    return null;
});
r1Try('foreach ref interval', function () {
    $i = new DateInterval('P1D');
    foreach ($i as $k => &$v) {
        $v = 99;
    }
    return [$i->y, $i->d];
});
r1Try('magic subclass interval', function () {
    $m = new R1MagicInterval('P2D');
    $r1 = &$m->d;
    $r1 = 9;
    $r2 = &$m->unknown;
    $r2 = 8;
    return [$m->d, $m->events];
});

echo "=== P0-1: DatePeriod Virtual Readonly & Dynamic ===\n";
r1Try('period ref start', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    $r = &$p->start;
    return $r;
});
r1Try('period bump recurrences', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    r1Bump($p->recurrences);
    return null;
});
r1Try('period assignOp recurrences', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    $p->recurrences += 1;
    return null;
});
r1Try('period inc recurrences', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    $p->recurrences++;
    return null;
});
r1Try('period unset dim start', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    unset($p->start['k']);
    return null;
});
r1Try('period unset nested dim start', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    unset($p->start['k']['m']);
    return null;
});
r1Try('period dyn ref', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    $r = &$p->dyn;
    $r = 42;
    return $p->dyn;
});

echo "=== P0-1: DateTime & DateTimeZone Pseudo-Properties ===\n";
r1Try('datetime ref date', function () {
    $d = new DateTime('2020-01-01');
    $_ = (array) $d;
    $r = &$d->date;
    $r = 'x';
    return [$r, $d->format('Y-m-d')];
});
r1Try('datetimezone ref timezone', function () {
    $z = new DateTimeZone('UTC');
    $_ = (array) $z;
    $r = &$z->timezone;
    $r = 'Europe/Paris';
    return [$r, $z->getName()];
});

echo "=== P1-2: DatePeriod Fresh Copies & Nested Readonly Errors ===\n";
r1Try('period start modify isolated', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    $p->start->modify('+1 year');
    return [
        $p->getStartDate()->format('Y'),
        $p->start === $p->start,
        $p->getStartDate() === $p->getStartDate(),
        $p->interval === $p->interval,
    ];
});
r1Try('period nested interval write', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    try {
        $p->interval->d = 7;
    } catch (Error $e) {
        echo $e->getMessage(), "\n";
    }
    return $p->getDateInterval()->d;
});
r1Try('period nested interval inc and assignOp', function () {
    $p = new R1SubPeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    try {
        $p->interval->d++;
    } catch (Error $e) {
        echo $e->getMessage(), "\n";
    }
    try {
        $p->interval->d += 3;
    } catch (Error $e) {
        echo $e->getMessage(), "\n";
    }
    return $p->getDateInterval()->d;
});
r1Try('period nested start dynamic write', function () {
    $p = new DatePeriod(new DateTime('2020-01-01'), new DateInterval('P1D'), 1);
    $p->start->foo = 1;
    return null;
});
r1Try('period subclass start alias and gc', function () {
    $s = new R1SubDT('2020-01-01');
    $q = new DatePeriod($s, new DateInterval('P1D'), 1);
    try {
        $q->start->p = $q;
    } catch (Error $e) {
        echo $e->getMessage(), "\n";
    }
    try {
        unset($q->start->p);
    } catch (Error $e) {
        echo $e->getMessage(), "\n";
    }
    try {
        $r = &$q->start->p;
    } catch (Error $e) {
        echo $e->getMessage(), "\n";
    }
    $copy = $q->start;
    $copy->p = 'local';
    $s->tag = 'changed';
    $it = $q->getIterator();
    $it->rewind();
    $info = [
        $q->getStartDate()->p === null,
        $copy->p,
        $q->getStartDate()->tag,
        get_class($q->start),
        get_class($q->current),
        $q->current === $q->current,
    ];
    unset($q, $s, $it, $copy);
    $info[] = gc_collect_cycles();
    return $info;
});

echo "=== P1-3: DatePeriod ISO-8601 Parser ===\n";
function r1ShowIso(string $spec): void {
    echo "ISO [$spec]\n";
    try {
        $p = DatePeriod::createFromISO8601String($spec);
        $dates = [];
        foreach ($p as $d) {
            $dates[] = get_class($d) . ':' . $d->format('Y-m-d H:i T e');
        }
        $ser = $p->getStartDate()->__serialize();
        echo '  dates(', count($dates), '): ', implode(', ', $dates), "\n";
        echo '  startTz=', $ser['timezone_type'], '/', $ser['timezone'],
             ' end=', ($p->getEndDate() ? $p->getEndDate()->format('Y-m-d') : 'null'),
             ' recProp=', var_export($p->recurrences, true),
             ' getRec=', var_export($p->getRecurrences(), true), "\n";
    } catch (Throwable $e) {
        echo '  ', get_class($e), ': ', $e->getMessage(), "\n";
    }
}

foreach ([
    'R2/2012-07-01T00:00:00Z/P1D/2012-07-10T00:00:00Z',
    'R3/2012-07-01T00:00:00Z/P1M/2012-07-02T00:00:00Z',
    '2012-07-01T00:00:00Z/P1D/2012-07-04T00:00:00Z',
    'R2/20120701T100000Z/P1W',
    'R1/2012-07-01T00:00:00+02:00/PT1H',
    'R2/2012-07-01T00:00:00/P1D',
    'R2/2012-07-01/P1D',
    'R2/P1D/2012-07-01T00:00:00Z',
    'R0/2012-07-01T00:00:00Z/P1D',
] as $spec) {
    r1ShowIso($spec);
}

r1Try('ctor iso missing interval', function () {
    return new DatePeriod('R4/2012-07-01T00:00:00Z');
});
r1Try('ctor iso R/start/dur/end', function () {
    $p = new DatePeriod('R2/2012-07-01T00:00:00Z/P1D/2012-07-04T00:00:00Z');
    $out = [];
    foreach ($p as $d) {
        $out[] = get_class($d) . ':' . $d->format('Y-m-d T');
    }
    return [$out, $p->recurrences, $p->getRecurrences()];
});
