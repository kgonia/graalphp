<?php
// Advanced bootstrap for P0/P1 regression tests: typed/readonly props, DateTime, autoloaders,
// enum singletons, class_alias, error/exception handlers, closures with statics.

class TypedProps {
    public readonly string $name;
    public int $count;
    public ?string $nullable = null;
    public function __construct(string $name, int $count) {
        $this->name = $name;
        $this->count = $count;
    }
}

class WithUninitialized {
    public string $uninit;
    public int $ready = 0;
}

class UninitReadonly {
    public readonly int $val;
    public function init(int $v): void { $this->val = $v; }
}

// DateTime objects (B1InternalObject with B1DateState)
$frozen_date = new DateTimeImmutable('2026-01-15 12:00:00', new DateTimeZone('UTC'));
$frozen_zone = new DateTimeZone('America/New_York');
$frozen_mutable_date = new DateTime('2026-06-01 09:30:00', new DateTimeZone('Europe/London'));

// Typed/readonly properties
$typed_obj = new TypedProps('frozen', 100);
$typed_obj->nullable = 'has_value';

// Uninitialized typed property
$uninit_obj = new WithUninitialized();
$uninit_obj->ready = 42;
// $uninit_obj->uninit intentionally left uninitialized

// Readonly with deferred init
$readonly_obj = new UninitReadonly();
$readonly_obj->init(777);

// Autoloader
spl_autoload_register(function(string $class): void {
    // dummy autoloader that does nothing
});

// Error handler
set_error_handler(function(int $errno, string $errstr): bool {
    return true; // suppress all
});

// Exception handler
set_exception_handler(function(Throwable $ex): void {
    // swallow
});

// Class alias
class OriginalClass {
    public string $tag = 'original';
}
class_alias('OriginalClass', 'AliasedClass');
$aliased_obj = new AliasedClass();

// Closure with use and statics
$prefix = 'Hello';
$greeter = function(string $name) use ($prefix): string {
    static $calls = 0;
    $calls++;
    return $prefix . ' ' . $name . ' (' . $calls . ')';
};
// prime the static
$greeter('warmup');

// Shared references across globals
$shared = 'initial';
$alias_a = &$shared;
$alias_b = &$shared;

// Make everything global
global $frozen_date, $frozen_zone, $frozen_mutable_date;
global $typed_obj, $uninit_obj, $readonly_obj;
global $aliased_obj, $greeter, $prefix;
global $shared, $alias_a, $alias_b;
