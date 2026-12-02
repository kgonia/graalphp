<?php
class Shrink {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __toString(): string {
        global $a;
        if (count($a) > 3) { $a = ['p', 'q', 'r']; }
        return (string) $this->n;
    }
}
$a = [];
for ($i = 5; $i > 0; $i--) { $a[] = new Shrink($i); }
var_dump(array_multisort($a, SORT_STRING));
var_dump($a);
$b = [3 => 'c', 1 => 'a', 2 => 'b'];
$c = ['z', 'x', 'y'];
var_dump(array_multisort($b, $c), $b, $c);
