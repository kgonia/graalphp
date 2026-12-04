<?php
echo "never printed\n";
class Ok { #[ReturnTypeWillChange] public function f() {} }
#[\Attribute(\Attribute::TARGET_CLASS)]
final class Marker {}
#[returntypewillchange]
function f() {}
