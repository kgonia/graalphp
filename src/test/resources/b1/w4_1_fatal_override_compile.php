<?php
echo "never printed: the class links as it compiles\n";
function make() {
    class Lonely
    {
        public function a() {}

        #[\Override]
        public function missing() {}
    }
}
make();
