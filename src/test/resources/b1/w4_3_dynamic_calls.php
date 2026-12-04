<?php
function show($label, $fn) {
    try {
        $r = $fn();
        echo "$label => " . json_encode($r) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

class D {
    public function __construct(public string $tag) {}
    public function __destruct() { echo "~{$this->tag}\n"; }
}

class StrObj {
    public function __toString(): string { return 'greet'; }
}

class Base {
    public function greet($who) { return "hello $who"; }
    protected function prot($x) { return "prot:$x"; }
    private function priv($x) { return "priv:$x"; }
    public static function who($x = 0) { return static::class . ":$x"; }
    public function instWho() { return "inst:" . static::class; }
    public function __call($name, $args) { return "call:$name:" . implode(',', $args); }
    public static function __callStatic($name, $args) { return "cstatic:" . static::class . ":$name:" . implode(',', $args); }
    public function callOwn($m, $a) { return $this->$m($a); }
    public static function callSelf($m, $a = 1) { return self::$m($a); }
    public static function callStatic($m, $a = 1) { return static::$m($a); }
    public function callSelfInst($m) { return self::$m(); }
}

class Sub extends Base {
    public function callProt($m, $a) { return $this->$m($a); }
    public static function callParent($m, $a = 1) { return parent::$m($a); }
}

class Plain {
    public function ok() { return "ok"; }
    private function secret() { return "no"; }
    public function nonStatic() { return "ns"; }
}

$b = new Base();
$s = new Sub();
$p = new Plain();

// Dynamic instance method calls
$m = 'greet';
show("inst-basic", fn() => $b->$m('world'));
show("inst-case", fn() => $b->{'GREET'}('PHP'));
show("inst-priv-inside", fn() => $b->callOwn('priv', 7));
show("inst-prot-sub", fn() => $s->callProt('prot', 8));
show("inst-magic-missing", fn() => $b->{'unknown'}(1, 2));
show("inst-magic-invis", fn() => $b->{'priv'}(3));
show("inst-plain-invis", fn() => $p->{'secret'}());
show("inst-plain-undef", fn() => $p->{'nope'}());

// Dynamic static method calls & LSB
show("stat-named-cls", fn() => Base::{'who'}(5));
show("stat-self", fn() => Sub::callSelf('who', 2));
show("stat-static", fn() => Sub::callStatic('who', 3));
show("stat-parent", fn() => Sub::callParent('who', 4));
show("stat-magic", fn() => Sub::callStatic('missing', 9));
show("stat-var-cls-str", fn() => ($cls = Sub::class)::{'who'}(6));
show("stat-var-cls-obj", fn() => $s::{'who'}(7));
show("stat-nonstatic-this", fn() => $s->callSelfInst('instWho'));
show("stat-nonstatic-magic", fn() => $s->callSelfInst('missing'));
show("stat-nonstatic-err", fn() => Plain::{'nonStatic'}());

// Invalid method names & receiver/class error precedence
$vint = 123; $vnull = null; $so = new StrObj(); $mhi = 'greet';
show("err-meth-int", fn() => $b->{$vint}());
show("err-meth-null", fn() => $b->{$vnull}());
show("err-meth-strobj", fn() => $b->{$so}());
show("err-nonobj-str", fn() => $vnull->{$mhi}());
show("err-nonobj-int", fn() => $vnull->{$vint}());
show("err-stat-int", fn() => Base::{$vint}());
show("err-stat-strobj", fn() => Base::{$so}());
show("err-stat-missing-cls", fn() => NoSuchCls::{$vint}());
show("err-stat-null-cls", fn() => $vnull::{$vint}());

// D17 refcounting on dynamic method error
echo "--- D17 dyn method invalid name ---\n";
try {
    (new D("recv"))->{new D("mname")}();
} catch (Error $e) {
    echo "caught: " . $e->getMessage() . "\n";
}
