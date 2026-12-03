<?php
// P0-2: P::f(self $a) overridden by Q::f(self $a) must be rejected (contravariance violation)
class P { function f(self $a) {} }
class Q extends P { function f(self $a) {} }
echo "never\n";
