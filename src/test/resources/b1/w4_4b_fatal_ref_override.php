<?php
class P {
    public function &m() { $x = 1; return $x; }
}
class C extends P {
    public function m() { return 1; }
}
