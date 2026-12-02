<?php
// timezone_open() of a Stringable (Truffle PHP): Z_PARAM_PATH_STR converts the argument once, then refuses a NUL in
// its string with timezone_open()'s own ValueError (never false).
class Zone {
    public function __construct(private string $name) {}
    public function __toString(): string { echo "[toString]"; return $this->name; }
}
foreach (["UTC\0x", "Europe/Warsaw", "\0"] as $name) {
    try {
        $zone = timezone_open(new Zone($name));
        echo " ", $zone === false ? 'false' : $zone->getName(), "\n";
    } catch (ValueError $e) {
        echo " ", get_class($e), ": ", $e->getMessage(), "\n";
    }
}
try {
    timezone_open([]);
} catch (TypeError $e) {
    echo get_class($e), ": ", $e->getMessage(), "\n";
}
