<?php
// P0-2: user interface return type incompatibility must be rejected
interface I { function f(): int; }
class C implements I { public function f(): string { return "x"; } }
echo "never\n";
