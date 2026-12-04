<?php
abstract class Shape { abstract public function __construct(); }
class Square extends Shape { #[\Override] public function __construct() {} }
class Tile extends Square { #[\Override] public function __construct() {} }
echo "abstract prototypes count\n";
class Plain { public function __construct() {} }
function declare_late() {
    class Fancy extends Plain
    {
        #[\Override]
        public function __construct() {}
    }
}
declare_late();
