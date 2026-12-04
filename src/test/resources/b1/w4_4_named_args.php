<?php
function j($v) { return json_encode($v); }
function trap(string $label, callable $fn) {
    try {
        echo "$label => " . j($fn()) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}
function side($tag, $val) { echo "side:$tag\n"; return $val; }

class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
}

function f3($a, $b = 20, $c = 30) { return [$a, $b, $c]; }
function fvar($a, ...$rest) { return [$a, $rest]; }
function fref($a, &$b, $c = 3) { $b = $a + $c; return $b; }
function frefvar(&...$items) {
    foreach ($items as $k => &$v) { $v .= "!"; }
    return $items;
}
function fga($a, $b = 20, $c = 30) { return func_get_args(); }
function retVal() { return 42; }

class Greeter {
    public array $log;
    public function __construct($a, $b = "B", $c = "C") { $this->log = [$a, $b, $c]; }
    public function greet($who, $punct = "!", $prefix = "Hi ") { return $prefix . $who . $punct; }
    public static function stat($x, $y = 10) { return $x * $y; }
}
class NoCtor {}
class Magic {
    public function __call($name, $args) { return ["call:$name", $args]; }
    public static function __callStatic($name, $args) { return ["static:$name", $args]; }
}

// 1. User function positional + named + skipping defaults
trap("reorder", fn() => f3(c: 3, a: 1));
trap("mixed", fn() => f3(1, c: 9));
trap("all-named", fn() => f3(b: 2, c: 3, a: 1));
trap("fga-skip", fn() => fga(c: 99, a: 1));
trap("fga-reorder", fn() => fga(b: 2, a: 1));

// 2. Named + unpack combos (unpack must precede named args at compile time)
$u1 = ["c" => 300];
$u2 = [2];
trap("pos-unpack-named", fn() => f3(1, ...$u1, b: 200));
trap("unpack-named", fn() => f3(1, ...$u2, c: 9));
trap("variadic-named", fn() => fvar(1, x: 10, y: 20));
trap("variadic-mixed", fn() => fvar(a: 1, x: 10, y: 20));

// 3. Error cases
trap("err-req-skip", fn() => f3(b: 2));
trap("err-too-few-var", fn() => fvar());
trap("err-unknown", fn() => f3(1, nope: 2));
trap("err-dup", fn() => f3(a: 1, a: 2));
trap("err-pos-dup", fn() => f3(1, a: 2));
trap("err-unpack-dup", fn() => f3(...["a" => 1], a: 2));
trap("err-unpack-pos-after", fn() => f3(...["b" => 2, 0 => 1]));
trap("err-noctor", fn() => new NoCtor(x: 1));

// 4. Evaluation order: CV undef vs side effect on unknown named param
trap("eval-undef-unknown", fn() => f3(nope: $neverDefined));
trap("eval-side-unknown", fn() => f3(nope: side("unk", 1)));
trap("eval-side-dup", fn() => f3(a: side("d1", 1), a: side("d2", 2)));

// 5. By-ref named arguments
$x = 0;
trap("ref-cv", function() use (&$x) { return [fref(c: 7, b: $x, a: 5), $x]; });
trap("ref-lit", fn() => fref(a: 1, b: 2));
trap("ref-call", fn() => fref(a: 1, b: retVal()));
$p = "p"; $q = "q";
trap("ref-var", function() use (&$p, &$q) {
    $r = frefvar(first: $p, second: $q);
    return [$r, $p, $q];
});

// 6. Methods, constructors, closures, magic
$g = new Greeter(c: "CC", a: "AA");
trap("ctor", fn() => $g->log);
trap("method", fn() => $g->greet(prefix: "Yo ", who: "Bob"));
$mName = "greet";
trap("dyn-method", fn() => $g->$mName(punct: "?", who: "Ann"));
trap("static", fn() => Greeter::stat(y: 3, x: 4));
$cls = Greeter::class; $sm = "stat";
trap("dyn-static", fn() => $cls::$sm(y: 5, x: 6));
$cl = fn($a, $b = 10) => $a - $b;
trap("closure", fn() => $cl(b: 3, a: 10));
$mg = new Magic();
trap("magic-call", fn() => $mg->foo(1, k: 2, m: 3));
trap("magic-static", fn() => Magic::bar(1, k: 2));

// 7. call_user_func / call_user_func_array
trap("cuf-fn", fn() => call_user_func("f3", c: 7, a: 2));
trap("cuf-method", fn() => call_user_func([$g, "greet"], prefix: "Hey ", who: "Z"));
trap("cuf-var", fn() => call_user_func("fvar", a: 5, z: 9));
trap("cuf-magic", fn() => call_user_func([$mg, "go"], 1, k: 2));
trap("cufa-fn", fn() => call_user_func_array("f3", ["c" => 8, "a" => 3]));
trap("cufa-var", fn() => call_user_func_array("fvar", ["a" => 4, "k1" => 10, "k2" => 20]));
trap("cufa-magic", fn() => call_user_func_array([$mg, "go"], [1, "x" => 2]));

// 8. Builtins with named arguments
trap("bi-str-replace", fn() => str_replace(subject: "a-b-a", replace: "X", search: "a"));
trap("bi-substr", fn() => substr(offset: 2, string: "abcdef", length: 3));
trap("bi-slice", fn() => array_slice(array: [10, 20, 30, 40], offset: 1, preserve_keys: true));
trap("bi-html", fn() => htmlspecialchars(string: "<a&b>", double_encode: false));
trap("bi-err-req", fn() => substr(offset: 1));
trap("bi-err-unk", fn() => strlen(nope: "abc"));

// 9. D17 cleanup on error mid-call
echo "--- D17 named error cleanup ---\n";
try {
    f3(a: new D("ok1"), nope: new D("bad2"));
} catch (Error $e) {
    echo "caught: " . $e->getMessage() . "\n";
}
echo "--- D17 omitted required cleanup ---\n";
try {
    f3(b: new D("bval"));
} catch (ArgumentCountError $e) {
    echo "caught: " . $e->getMessage() . "\n";
}
