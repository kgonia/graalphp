<?php
// P2-a: protected __construct does not inherit parent root unless parent's is abstract
class CRoot { protected function __construct() {} }
class CL extends CRoot { static function mk($c) { return new $c; } }
class CR extends CRoot { protected function __construct() { echo "CR\n"; } }
try {
    CL::mk('CR');
} catch (Error $e) {
    echo "p2a-concrete: ", $e->getMessage(), "\n";
}

abstract class ARoot { abstract protected function __construct(); }
class AL extends ARoot {
    protected function __construct() {}
    static function mk($c) { return new $c; }
}
class AR extends ARoot { protected function __construct() { echo "AR\n"; } }
class AR2 extends AR { protected function __construct() { echo "AR2\n"; } }
AL::mk('AR');
AL::mk('AR2');

// P2-d: is_callable([$this, 'f']) with private shadowing + __call fallback
class BasePriv {
    private function f() { return 'BasePriv::f'; }
    public function check() {
        var_dump(is_callable([$this, 'f']));
        return call_user_func([$this, 'f']);
    }
}
class ChildPriv extends BasePriv {
    private function f() { return 'ChildPriv::f'; }
}
var_dump((new ChildPriv)->check());

class PrivWithCall {
    private function secret() { return 'secret'; }
    public function __call($m, $a) { return "call:$m:" . count($a); }
}
$pwc = new PrivWithCall;
var_dump(is_callable([$pwc, 'secret']));
var_dump(call_user_func([$pwc, 'secret'], 1, 2));

// P2-e: call_user_func falls back to __callStatic for inaccessible static/non-static methods
class StaticMagic {
    private static function priv() { return 'priv'; }
    private function privInst() { return 'privInst'; }
    public static function __callStatic($m, $a) { return "cs:$m:" . static::class . ":" . implode(',', $a); }
}
class SubStaticMagic extends StaticMagic {}
var_dump(is_callable(['StaticMagic', 'priv']));
var_dump(call_user_func(['StaticMagic', 'priv'], 'x'));
var_dump(call_user_func('StaticMagic::priv', 'y'));
var_dump(call_user_func(['SubStaticMagic', 'priv'], 'z'));
var_dump(is_callable(['StaticMagic', 'privInst']));
var_dump(call_user_func(['StaticMagic', 'privInst'], 'w'));
