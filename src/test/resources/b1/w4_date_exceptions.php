<?php
date_default_timezone_set('UTC');

function show(Throwable $e): void {
    echo get_class($e), ': ', str_replace("\0", '\0', $e->getMessage()), "\n";
}

echo "=== DateException & DateError Hierarchy ===\n";
$hierarchy = [
    [new DateError('e1'), Error::class],
    [new DateObjectError('e2'), DateError::class],
    [new DateRangeError('e3'), DateError::class],
    [new DateException('x1'), Exception::class],
    [new DateInvalidTimeZoneException('x2'), DateException::class],
    [new DateInvalidOperationException('x3'), DateException::class],
    [new DateMalformedStringException('x4'), DateException::class],
    [new DateMalformedIntervalStringException('x5'), DateException::class],
    [new DateMalformedPeriodStringException('x6'), DateException::class],
];
foreach ($hierarchy as [$inst, $parent]) {
    echo get_class($inst), ' instanceof ', $parent, '=', ($inst instanceof $parent ? 'true' : 'false'), "\n";
}

class UninitDT extends DateTime { public function __construct() {} }
class UninitTZ extends DateTimeZone { public function __construct() {} }
class UninitDI extends DateInterval { public function __construct() {} }
class UninitDP extends DatePeriod { public function __construct() {} }

try { (new UninitDT())->format('Y'); } catch (Throwable $e) { show($e); }
try { var_dump((new UninitDT()) == new DateTime('2024-01-01')); } catch (Throwable $e) { show($e); }
try { (new UninitTZ())->getName(); } catch (Throwable $e) { show($e); }
try { var_dump((new UninitTZ()) == new DateTimeZone('UTC')); } catch (Throwable $e) { show($e); }
try { (new UninitDI())->format('%d'); } catch (Throwable $e) { show($e); }
try { (new UninitDP())->getStartDate(); } catch (Throwable $e) { show($e); }
try { DateTimeImmutable::createFromTimestamp(INF); } catch (Throwable $e) { show($e); }
try { DateTimeImmutable::createFromTimestamp(1e30); } catch (Throwable $e) { show($e); }
try { (new DateTime('2024-01-01'))->setMicrosecond(-1); } catch (Throwable $e) { show($e); }
try { (new DateTime('2024-01-01'))->setMicrosecond(1000000); } catch (Throwable $e) { show($e); }
try { new DateTimeZone('Invalid/Zone'); } catch (Throwable $e) { show($e); }
try { (new DateTimeImmutable('2024-01-15'))->sub(DateInterval::createFromDateString('next monday')); } catch (Throwable $e) { show($e); }
try { new DateTime('definitely bad date'); } catch (Throwable $e) { show($e); }
try { (new DateTime('2024-01-01'))->modify('definitely bad mod'); } catch (Throwable $e) { show($e); }
try { new DateInterval('PT'); } catch (Throwable $e) { show($e); }
try { DateInterval::createFromDateString('definitely bad interval'); } catch (Throwable $e) { show($e); }
try { DateInterval::createFromDateString('2024-05-01'); } catch (Throwable $e) { show($e); }
try { new DatePeriod(new DateTime('2024-01-01'), new DateInterval('P1D'), 0); } catch (Throwable $e) { show($e); }
try { DatePeriod::createFromISO8601String('R0/2024-01-01T00:00:00Z/P1D'); } catch (Throwable $e) { show($e); }
try { DatePeriod::createFromISO8601String('2024-01-01T00:00:00Z/2024-01-05T00:00:00Z'); } catch (Throwable $e) { show($e); }
try { DatePeriod::createFromISO8601String('bad-iso'); } catch (Throwable $e) { show($e); }
try { DateTime::createFromFormat('Y-m-d', "2024-01-01\0x"); } catch (Throwable $e) { show($e); }
try { $p = new DatePeriod(new DateTimeImmutable('2024-01-01'), new DateInterval('P1D'), 1); $p->start = null; } catch (Throwable $e) { show($e); }
try { $p = new DatePeriod(new DateTimeImmutable('2024-01-01'), new DateInterval('P1D'), 1); unset($p->start); } catch (Throwable $e) { show($e); }
