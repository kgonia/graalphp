<?php
date_default_timezone_set('UTC');

trait FormattingHelpers {
    public function isoDate(): string {
        return $this->format('Y-m-d');
    }
}

class MiniCarbon extends DateTimeImmutable {
    use FormattingHelpers;

    public string $locale;
    protected int $mutations = 0;
    private string $secret;

    public function __construct(string $time = 'now', ?DateTimeZone $tz = null, string $locale = 'en', string $secret = 's0') {
        parent::__construct($time, $tz);
        $this->locale = $locale;
        $this->secret = $secret;
    }

    public function __clone(): void {
        $this->mutations++;
    }

    #[\Override]
    public function format(string $format): string {
        return '[' . $this->locale . '] ' . parent::format($format);
    }

    public function rawFormat(string $format): string {
        return parent::format($format);
    }

    public function addDays(int $days): static {
        return $this->modify(($days >= 0 ? '+' : '') . $days . ' days');
    }

    public function info(): string {
        return get_class($this) . '(' . $this->rawFormat('Y-m-d H:i:s.u e') . ', locale=' . $this->locale . ', mut=' . $this->mutations . ', sec=' . $this->secret . ')';
    }

    public static function parseCustom(string $fmt, string $val): static|false {
        return static::createFromFormat($fmt, $val, new DateTimeZone('UTC'));
    }
}

class ChildCarbon extends MiniCarbon {}

class MutableCarbon extends DateTime implements DateTimeInterface {
    public string $name = 'mut';

    public function bump(): static {
        return $this->modify('+1 hour');
    }
}

$c1 = new MiniCarbon('2024-05-10 08:00:00.250000', new DateTimeZone('Europe/Warsaw'), 'pl', 'top-secret');
echo $c1->info(), "\n";
echo "override format: ", $c1->format('Y-m-d H:i'), " | trait: ", $c1->isoDate(), "\n";

$c2 = $c1->addDays(5)->setTime(12, 30, 0, 500000);
echo "c1 unchanged: ", $c1->info(), "\n";
echo "c2 mutated:   ", $c2->info(), "\n";

$c3 = clone $c2;
echo "c3 cloned:    ", $c3->info(), "\n";

echo "=== Late Static Binding Factories on Subclasses ===\n";
$f1 = MiniCarbon::createFromFormat('!Y-m-d', '2025-01-15', new DateTimeZone('UTC'));
$f2 = ChildCarbon::parseCustom('!Y-m-d', '2025-02-20');
$mc = new MutableCarbon('2025-03-01 10:00:00 UTC');
$mc->name = 'custom-mut';
$mc->bump();
$f3 = ChildCarbon::createFromMutable($mc);
$f4 = ChildCarbon::createFromInterface($c2);
$f5 = ChildCarbon::createFromTimestamp(1700000000.5);
$f6 = MutableCarbon::createFromImmutable($c2);
$f7 = MutableCarbon::createFromInterface($f2);
$cb = [ChildCarbon::class, 'createFromFormat'];
$f8 = $cb('!Y-m-d', '2026-12-04', new DateTimeZone('UTC'));

echo get_class($f1), ": ", $f1->rawFormat('Y-m-d'), "\n";
echo get_class($f2), ": ", $f2->rawFormat('Y-m-d'), "\n";
echo get_class($f3), ": ", $f3->rawFormat('Y-m-d H:i'), "\n";
echo get_class($f4), ": ", $f4->rawFormat('Y-m-d H:i:s.u'), "\n";
echo get_class($f5), ": ", $f5->rawFormat('Y-m-d H:i:s.u e'), "\n";
echo get_class($f6), ": ", $f6->format('Y-m-d H:i:s.u'), " name=", $f6->name, "\n";
echo get_class($f7), ": ", $f7->format('Y-m-d'), "\n";
echo get_class($f8), ": ", $f8->rawFormat('Y-m-d'), "\n";

echo "=== Cross-Class Comparisons, Diff & DatePeriod with Subclass ===\n";
$plain = new DateTime('2024-05-15 12:30:00.500000', new DateTimeZone('Europe/Warsaw'));
var_dump($c2 == $plain, $c2 <=> $plain, $c1 < $plain, $plain > $c1);
echo "diff days: ", $c1->diff($plain)->days, "\n";

$period = new DatePeriod($c1, new DateInterval('P1D'), 2);
echo "period start: ", $period->getStartDate()->rawFormat('Y-m-d'), " (", get_class($period->getStartDate()), ")\n";
foreach ($period as $idx => $item) {
    echo "  step $idx: ", get_class($item), " ", $item->format('Y-m-d'), "\n";
}

echo "=== Dump, Serialize & var_export on Subclass ===\n";
var_dump($c2);
var_dump(get_object_vars($c2));
$ser = serialize($c2);
echo str_replace("\0", '\0', $ser), "\n";
$restored = unserialize($ser);
echo "unserialized: ", $restored->info(), "\n";
$exported = eval('return ' . var_export($c2, true) . ';');
echo "set_state:    ", get_class($exported), " ", $exported->format('Y-m-d H:i:s.u e'), "\n";
