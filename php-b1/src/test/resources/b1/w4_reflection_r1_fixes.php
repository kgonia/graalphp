<?php
namespace FixR1;

#[\Attribute(\Attribute::TARGET_ALL | \Attribute::IS_REPEATABLE)]
class Note {
    public function __construct(public mixed $a = null, public mixed $b = 'ok') {}
}

interface Spec {
    public const KIND = 'spec';
    public function describe(int $n): string;
}

trait Stamp {
    public function tick(): int {
        static $count = 10;
        return ++$count;
    }
}

#[Note(OtherStamp::TAG_N, b: [1, 'k' => 'v'])]
#[Note]
abstract class BaseBox implements Spec {
    public const BASE_N = 4;
    protected const LABEL = 'box';
    final public const LOCKED = true;
    public static int $shared = 2;
    protected string $title = 'seed';
    public readonly string $code;

    public static function ping(): int { return 1; }
    abstract public function compute(?string $in = null): mixed;
    public function step(): int {
        static $a = 1;
        static $b;
        static $c = self::BASE_N + 3;
        if (false) { static $dead = 'never'; }
        return ++$a;
    }
}

final class ConcreteBox extends BaseBox {
    use Stamp;
    public function __construct(#[Note('id')] public readonly int $id = 9) {
        $this->code = 'c9';
    }
    public function describe(int $n): string { return 'd' . $n; }
    public function compute(?string $in = null): mixed { return $in; }
    final public function step(): int { return parent::step(); }
}

class OtherStamp {
    public const TAG_N = 4;
    use Stamp;
}

function seedVal(): int { return 30; }

function tracked(int $x, string $y = 'hi'): int {
    static $dyn = seedVal();
    $dyn += $x;
    return $dyn;
}

function checkClosureSerialize(): void {
    $cases = [
        'unser_closure' => fn() => \unserialize('O:7:"Closure":0:{}'),
        'unser_closure_lc' => fn() => \unserialize('O:7:"closure":0:{}'),
        'unser_pair' => fn() => \unserialize('a:2:{i:0;O:8:"stdClass":0:{}i:1;O:7:"Closure":0:{}}'),
        'ser_closure' => fn() => \serialize(fn() => 1),
        'ser_rc' => fn() => \serialize(new \ReflectionClass(\stdClass::class)),
        'unser_rc' => fn() => \unserialize('O:15:"ReflectionClass":0:{}'),
    ];
    foreach ($cases as $k => $fn) {
        try {
            \var_dump($fn());
        } catch (\Throwable $e) {
            echo $k, ': ', \get_class($e), ': ', $e->getMessage(), "\n";
        }
    }
    $rc = new \ReflectionClass(\Closure::class);
    $cl = fn(int $v): int => $v + 1;
    \var_dump($cl instanceof \Closure, $rc->isFinal(), $rc->isInternal(), $rc->isInstantiable(), $rc->getExtensionName());
    echo (string)$rc;
}

function checkDocEnumAndSurface(): void {
    $rc = new \ReflectionClass(ConcreteBox::class);
    $rm = $rc->getMethod('describe');
    $rf = new \ReflectionFunction(__NAMESPACE__ . '\tracked');
    $rp = $rc->getProperty('id');
    $rcc = $rc->getReflectionConstant('BASE_N');
    \var_dump(
        $rc->getDocComment(),
        $rm->getDocComment(),
        $rf->getDocComment(),
        $rp->getDocComment(),
        $rcc->getDocComment(),
        (new \ReflectionClass(\stdClass::class))->getDocComment(),
        (new \ReflectionFunction('strlen'))->getDocComment()
    );
    \var_dump(
        $rc->isEnum(),
        (new \ReflectionClass(Spec::class))->isEnum(),
        (new \ReflectionClass(Stamp::class))->isEnum(),
        $rc->isIterateable(),
        $rc->getExtensionName(),
        $rf->returnsReference(),
        $rm->returnsReference(),
        (new \ReflectionFunction('strlen'))->returnsReference(),
        (new \ReflectionFunction('strlen'))->getExtensionName(),
        $rm->hasPrototype(),
        $rc->getMethod('ping')->hasPrototype(),
        $rp->isFinal(),
        $rp->isDynamic(),
        $rp->isVirtual(),
        $rp->hasHooks(),
        $rp->getHooks(),
        $rcc->isEnumCase(),
        \class_exists('Reflection'),
        \class_exists('ReflectionEnum'),
        \method_exists(\ReflectionClass::class, 'newLazyGhost'),
        \method_exists(\ReflectionFunctionAbstract::class, 'hasTentativeReturnType')
    );
    try {
        new \ReflectionEnum(\stdClass::class);
    } catch (\ReflectionException $e) {
        echo $e->getMessage(), "\n";
    }
}

function checkStaticVariables(): void {
    $baseMethod = new \ReflectionMethod(BaseBox::class, 'step');
    echo 'base before: ', \json_encode($baseMethod->getStaticVariables()), "\n";
    $box = new ConcreteBox();
    \var_dump($box->step());
    echo 'base after: ', \json_encode($baseMethod->getStaticVariables()), "\n";

    $rf = new \ReflectionFunction(__NAMESPACE__ . '\tracked');
    echo 'tracked before: ', \json_encode($rf->getStaticVariables()), "\n";
    \var_dump(tracked(5));
    echo 'tracked after: ', \json_encode($rf->getStaticVariables()), "\n";
    $fcc = tracked(...);
    echo 'fcc: ', \json_encode((new \ReflectionFunction($fcc))->getStaticVariables()), "\n";

    $other = new OtherStamp();
    \var_dump($box->tick());
    echo 'stamp1: ', \json_encode((new \ReflectionMethod(ConcreteBox::class, 'tick'))->getStaticVariables()), "\n";
    echo 'stamp2: ', \json_encode((new \ReflectionMethod(OtherStamp::class, 'tick'))->getStaticVariables()), "\n";
    \var_dump($other->tick());

    $sharedRef = 'v1';
    $closures = [];
    foreach ([3, 7] as $delta) {
        $closures[] = function (int $p = 2) use ($delta, &$sharedRef): int {
            static $acc = 100;
            $acc += $delta + $p;
            return $acc;
        };
    }
    [$c1, $c2] = $closures;
    echo 'c1 before: ', \json_encode((new \ReflectionFunction($c1))->getStaticVariables()), "\n";
    \var_dump($c1());
    $sharedRef = 'v2';
    echo 'c1 after: ', \json_encode((new \ReflectionFunction($c1))->getStaticVariables()), "\n";
    echo 'c2 untouched: ', \json_encode((new \ReflectionFunction($c2))->getStaticVariables()), "\n";
    echo 'strlen sv: ', \json_encode((new \ReflectionFunction('strlen'))->getStaticVariables()), "\n";
    echo (string)(new \ReflectionFunction($c1));
}

function checkModifiersAndStrings(): void {
    $masks = [
        0,
        \ReflectionMethod::IS_PUBLIC,
        \ReflectionMethod::IS_PROTECTED,
        \ReflectionMethod::IS_PRIVATE,
        \ReflectionMethod::IS_STATIC | \ReflectionMethod::IS_PUBLIC,
        \ReflectionMethod::IS_ABSTRACT | \ReflectionMethod::IS_PROTECTED,
        \ReflectionMethod::IS_FINAL | \ReflectionMethod::IS_PUBLIC,
        \ReflectionProperty::IS_PUBLIC | \ReflectionProperty::IS_PROTECTED_SET | \ReflectionProperty::IS_READONLY,
        \ReflectionProperty::IS_PRIVATE_SET | \ReflectionProperty::IS_VIRTUAL,
        \ReflectionClass::IS_READONLY | \ReflectionClass::IS_FINAL,
        -1,
    ];
    foreach ($masks as $m) {
        echo $m, ': ', \json_encode(\Reflection::getModifierNames($m)), "\n";
    }
    $rc = new \ReflectionClass(ConcreteBox::class);
    echo (string)(new \ReflectionClass(BaseBox::class));
    echo (string)$rc;
    echo (string)(new \ReflectionClass(Spec::class));
    echo (string)(new \ReflectionClass(Stamp::class));
    echo (string)$rc->getMethod('describe');
    echo (string)$rc->getProperty('title');
    echo (string)$rc->getReflectionConstant('LOCKED');
    $dyn = new \stdClass();
    $dyn->extra = 42;
    $ro = new \ReflectionObject($dyn);
    \var_dump($ro->getProperty('extra')->isDynamic());
    echo (string)$ro;
    echo (string)(new \ReflectionFunction(__NAMESPACE__ . '\tracked'));
    echo (string)(new \ReflectionFunction('strlen'));
    foreach ((new \ReflectionClass(BaseBox::class))->getAttributes() as $attr) {
        echo (string)$attr;
    }
}

checkClosureSerialize();
checkDocEnumAndSurface();
checkStaticVariables();
checkModifiersAndStrings();
