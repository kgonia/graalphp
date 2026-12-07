<?php
// Bootstrap script for freeze test: sets up globals, objects, closures, refs, statics, constants.

class Counter {
    public int $count = 0;
    public string $name;
    public function __construct(string $name) {
        $this->name = $name;
    }
    public function increment(): int {
        return ++$this->count;
    }
}

class WithDestructor {
    public string $tag;
    public function __construct(string $tag) {
        $this->tag = $tag;
    }
    public function __destruct() {
    }
}

class Node {
    public ?Node $next = null;
    public string $label;
    public function __construct(string $label) {
        $this->label = $label;
    }
}

function boot_greeter(string $prefix): Closure {
    return function(string $name) use ($prefix): string {
        return $prefix . ' ' . $name;
    };
}

function boot_counter(): int {
    static $n = 0;
    return ++$n;
}

// all variables must be global so the freeze snapshot captures them
global $counter, $destructor_obj, $greeter, $pure_array, $nested_array, $scalar, $number;
global $cycle_a, $cycle_b, $ref_target, $ref_a, $ref_b, $dynamic_obj;

$counter = new Counter('global');
$counter->count = 42;
$destructor_obj = new WithDestructor('boot');
$greeter = boot_greeter('Hello');
$pure_array = array(1, 2, 3);
$nested_array = array('a' => array(10, 20), 'b' => array(30, 40));
$scalar = 'frozen_string';
$number = 3.14;

// cyclic object graph
$cycle_a = new Node('A');
$cycle_b = new Node('B');
$cycle_a->next = $cycle_b;
$cycle_b->next = $cycle_a;

// PHP reference (alias)
$ref_target = 'shared';
$ref_a = &$ref_target;
$ref_b = &$ref_target;

// constant
define('BOOT_CONSTANT', 'bootstrapped');
define('BOOT_NUMBER', 999);

// function static: call once during bootstrap so static $n is 1
boot_counter();

// object with dynamic properties
$dynamic_obj = new stdClass();
$dynamic_obj->dynamic_prop = 'dynamic_value';
$dynamic_obj->another = 123;
