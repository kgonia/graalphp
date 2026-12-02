<?php
// __sleep() naming properties that hold null (declared, typed, protected, private, dynamic): B1's null is Java
// null, and each is still a property serialize() writes; a name with no property still warns.

echo "-- __sleep() naming null properties\n";
class Sleeper {
    public $x = null;
    public $y;
    public ?string $z = null;
    protected $p = null;
    private $q = null;
    public $set = 1;
    public function __sleep() { return ['x', 'y', 'z', 'p', 'q', 'set', 'd']; }
}
$s = new Sleeper();
$s->d = null;
echo str_replace("\0", '~', serialize($s)), "\n";
var_dump(unserialize(serialize($s)));
class Missing {
    public $x = null;
    public function __sleep() { return ['x', 'nope']; }
}
echo serialize(new Missing()), "\n";
echo "done\n";
