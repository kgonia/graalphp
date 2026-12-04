<?php
declare(strict_types=1);

#[Attribute(Attribute::TARGET_ALL)]
class Marker {}

#[Attribute(Attribute::TARGET_PROPERTY)]
class PropOnly {}

trait PromoTrait {
    public function __construct(public readonly int $fromTrait = 77) {}
}

class UsesPromoTrait {
    use PromoTrait;
}

class BasePromo {
    public string $label = 'base';
}

class ChildPromo extends BasePromo {
    public array $log = [];

    public function __construct(
        public int $a,
        protected string $b = 'defB',
        private ?int $c = null,
        public readonly int $r = 10,
        readonly string $implicitPub = 'pub',
        public $untyped = 'any',
        #[Override] #[Marker] public string $label = 'child',
        #[SensitiveParameter] #[PropOnly] public readonly string $secret = 's3cr3t',
    ) {
        $u = is_array($this->untyped) ? 'arr(' . count($this->untyped) . ')' : (string)$this->untyped;
        $this->log[] = "in_body:$this->a,$this->b," . ($this->c === null ? 'null' : $this->c) . ",$this->r,$this->implicitPub,$u,$this->label";
        // Mutating parameter variable after promotion does not change property
        $a = 999;
        $b = 'changed';
        $this->log[] = "after_param_mut:$this->a,$this->b,param_a=$a";
    }

    public function dumpProtectedPrivate(): string {
        return "$this->b|" . ($this->c === null ? 'null' : $this->c);
    }

    public function failWithTrace(#[SensitiveParameter] string $tok): void {
        throw new RuntimeException('boom');
    }
}

$obj = new ChildPromo(1);
echo implode("\n", $obj->log), "\n";
echo "props:", $obj->a, ",", $obj->dumpProtectedPrivate(), ",", $obj->r, ",", $obj->implicitPub, ",", $obj->untyped, ",", $obj->label, ",", $obj->secret, "\n";

$obj2 = new ChildPromo(2, 'customB', 42, 20, 'imp2', [1, 2], 'over', 'top');
echo "obj2:", $obj2->a, ",", $obj2->dumpProtectedPrivate(), ",", $obj2->r, ",", $obj2->implicitPub, ",", count($obj2->untyped), ",", $obj2->label, ",", $obj2->secret, "\n";

// Calling __construct twice fails on readonly promoted property
try {
    $obj->__construct(3);
} catch (Error $e) {
    echo "reconstruct:", $e->getMessage(), "\n";
}

// SensitiveParameter on promoted param masks value in exception trace
class TracePromo {
    public function __construct(#[SensitiveParameter] public readonly string $pw) {
        throw new RuntimeException('ctor_fail');
    }
}
try {
    new TracePromo('my_secret_pw');
} catch (RuntimeException $e) {
    $t = $e->getTrace();
    echo "trace_arg:", get_class($t[0]['args'][0]), "\n";
}

// Trait promoted constructor
$ut1 = new UsesPromoTrait();
$ut2 = new UsesPromoTrait(88);
echo "trait:", $ut1->fromTrait, ",", $ut2->fromTrait, "\n";
try {
    $ut1->fromTrait = 99;
} catch (Error $e) {
    echo "trait_mod:", $e->getMessage(), "\n";
}
