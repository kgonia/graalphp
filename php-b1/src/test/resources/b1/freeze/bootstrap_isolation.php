<?php
// Minimal bootstrap for isolation testing.

class IsoCounter {
    public int $value = 0;
}

global $iso_counter, $iso_array, $iso_string;
$iso_counter = new IsoCounter();
$iso_array = array(1, 2, 3);
$iso_string = 'original';
