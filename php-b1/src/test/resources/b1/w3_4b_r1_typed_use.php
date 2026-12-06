<?php
namespace A { function inc($x) { return $x+1; } function dec($x) { return $x-1; } const ONE=1; const TWO=2; }
namespace B { use function A\{inc, dec as down}; use const A\{ONE, TWO as DEUX}; echo ONE, DEUX, "\n", inc(1), down(1), "\n"; }
