<?php
// Resume for isolation: increment counter, mutate array, report values.
header('Content-Type: text/plain');

global $iso_counter, $iso_array, $iso_string;

$iso_counter->value = $iso_counter->value + 1;
$iso_array[] = $iso_counter->value;
$iso_string = 'mutated_' . $iso_counter->value;

echo "value=" . $iso_counter->value . "\n";
echo "array=" . implode(',', $iso_array) . "\n";
echo "string=" . $iso_string . "\n";
