<?php
class Base { public function kept() {} private function hidden() {} }
echo "before the declaration\n";
if (true) {
    class Child extends Base
    {
        #[\Override]
        public function kept() {}

        #[\Override]
        public function hidden() {}
    }
}
echo "never printed\n";
