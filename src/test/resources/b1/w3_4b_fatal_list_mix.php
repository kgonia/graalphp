<?php
// a list mixing keyed and unkeyed entries is a compile-time fatal error: nothing runs
echo "never printed\n";
[$a, 'k' => $b] = [1, 'k' => 2];
