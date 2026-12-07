<?php
// Resume script: verifies the restored state and mutates it.
header('Content-Type: text/plain');
header('X-Freeze-Mode: active');

global $counter, $destructor_obj, $greeter, $pure_array, $nested_array, $scalar, $number;
global $cycle_a, $cycle_b, $ref_a, $ref_b, $dynamic_obj;

// verify globals restored
echo "counter.name=" . $counter->name . "\n";
echo "counter.count=" . $counter->count . "\n";

// mutate: must not leak to next request
$counter->count = $counter->count + 100;
$scalar = 'mutated';

// verify pure arrays
echo "pure_array=" . implode(',', $pure_array) . "\n";
// mutate array
$pure_array[] = 999;

// verify nested array
echo "nested_a=" . implode(',', $nested_array['a']) . "\n";

// verify closure
echo "greet=" . $greeter('World') . "\n";

// verify cyclic references
echo "cycle=" . $cycle_a->label . "->" . $cycle_a->next->label . "->" . $cycle_a->next->next->label . "\n";

// verify aliases
echo "ref_a=" . $ref_a . "\n";
echo "ref_b=" . $ref_b . "\n";
// mutate alias: must affect both in this request
$ref_a = 'changed';
echo "ref_b_after=" . $ref_b . "\n";

// verify constants
echo "const=" . BOOT_CONSTANT . "\n";
echo "const_num=" . BOOT_NUMBER . "\n";

// verify function static
echo "boot_counter=" . boot_counter() . "\n";

// verify destructor object exists
echo "destructor=" . $destructor_obj->tag . "\n";

// verify dynamic object
echo "dynamic=" . $dynamic_obj->dynamic_prop . "\n";

// verify scalar
echo "number=" . $number . "\n";
