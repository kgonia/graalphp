<?php
// pack() of a float no 64-bit integer holds (Truffle PHP): zend_dval_to_lval's PHP 8.5 warning, the float as
// "%.*H" spells it at precision -1 (the shortest digits that round-trip), then the integer php-src packs.
var_dump(bin2hex(pack('c', 1e20)));
var_dump(bin2hex(pack('N', -1e30)));
var_dump(bin2hex(pack('q', NAN)));
var_dump(bin2hex(pack('Q', INF)));
var_dump(bin2hex(pack('q', -INF)));
var_dump(bin2hex(pack('q', 1.2345678901234567e20)));
var_dump(bin2hex(pack('J', 9.2233720368547758E+18)));
var_dump(bin2hex(pack('P', -9.2233720368547758E+18)));
var_dump(bin2hex(pack('C', "1e20")));
var_dump(bin2hex(pack('n*', 1.5, -2.5, 65537.9)));
