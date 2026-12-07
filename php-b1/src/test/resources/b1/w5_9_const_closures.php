<?php
// PHP 8.5 closures and first-class callables in constant expressions: class constants, property and static
// property defaults, parameter defaults and attribute arguments, resolved in the class's scope.

#[Attribute]
class Validator {
    public function __construct(public Closure $check) {}
}

class Rules {
    public const TRIM = trim(...);
    public const UPPER = static function (string $s): string { return strtoupper($s); };
    public const PIPELINE = [self::TRIM, self::UPPER, Rules::double(...)];

    public Closure $format = static function (int $n): string { return number_format($n); };
    public static Closure $counter = strlen(...);

    private static function double(string $s): string { return $s . $s; }
    private string $secret = 'hidden';

    public static Closure $peek = static function (Rules $r): string { return $r->secret; };

    #[Validator(static function (string $v): bool { return $v !== ''; })]
    public string $name = '';

    public static function apply(string $s, Closure $f = self::double(...)): string { return $f($s); }
}

function run(string $s, Closure ...$steps): string {
    foreach ($steps as $step) $s = $step($s);
    return $s;
}

echo run('  abc ', ...Rules::PIPELINE), "\n";
echo (Rules::UPPER)('upper'), "\n";
$r = new Rules();
echo ($r->format)(1234567), "\n";
echo (Rules::$counter)('four'), "\n";
echo (Rules::$peek)($r), "\n";
echo Rules::apply('x'), Rules::apply('y', strrev(...)), "\n";
var_dump(Rules::TRIM === Rules::TRIM);

$attr = (new ReflectionProperty(Rules::class, 'name'))->getAttributes()[0]->newInstance();
var_dump(($attr->check)(''), ($attr->check)('x'));

class Other {
    public Closure $bad = Rules::double(...);
}
try { new Other(); } catch (Error $e) { echo $e->getMessage(), "\n"; }

class Missing {
    public const M = Rules::nope(...);
}
try { Missing::M; } catch (Error $e) { echo $e->getMessage(), "\n"; }
