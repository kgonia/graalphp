<?php
function attempt(callable $f): void {
    try {
        var_dump($f());
    } catch (Throwable $e) {
        echo get_class($e), ": ", $e->getMessage(), "\n";
        for ($p = $e->getPrevious(); $p; $p = $p->getPrevious()) {
            echo "  previous ", get_class($p), ": ", $p->getMessage(), "\n";
        }
    }
}

class Tracked {
    public static array $log = [];
    public string $tag;
    public string $val;
    public bool $throwOnDtor;

    public function __construct(string $tag, string $val = "42", bool $throwOnDtor = false) {
        $this->tag = $tag;
        $this->val = $val;
        $this->throwOnDtor = $throwOnDtor;
        self::$log[] = "+$tag";
    }

    public function __toString(): string {
        self::$log[] = "str:$this->tag";
        return $this->val;
    }

    public function __destruct() {
        self::$log[] = "-$this->tag";
        if ($this->throwOnDtor) {
            throw new RuntimeException("dtor:$this->tag");
        }
    }
}

class PlainObj {
    public string $tag;
    public function __construct(string $tag) {
        $this->tag = $tag;
        Tracked::$log[] = "+plain:$tag";
    }
    public function __destruct() {
        Tracked::$log[] = "-plain:$this->tag";
    }
}

class ThrowsToStr {
    public string $tag;
    public function __construct(string $tag) {
        $this->tag = $tag;
        Tracked::$log[] = "+thr:$tag";
    }
    public function __toString(): string {
        Tracked::$log[] = "thr:$this->tag";
        throw new RuntimeException("tostr:$this->tag");
    }
    public function __destruct() {
        Tracked::$log[] = "-thr:$this->tag";
    }
}

class CbHost {
    public string $tag;
    public static ?CbHost $ref = null;

    public function __construct(string $tag) {
        $this->tag = $tag;
        Tracked::$log[] = "+cb:$tag";
    }
    public function __destruct() {
        Tracked::$log[] = "-cb:$this->tag";
    }
    public static function twice(string $v): string {
        return "$v|$v";
    }
    public function wrap(string $v): string {
        return "[$this->tag:$v]";
    }
    public function dropRef(string $v): string {
        Tracked::$log[] = "in:dropRef:$v";
        self::$ref = null;
        Tracked::$log[] = "after_null:dropRef:$this->tag";
        return "dropped:$v";
    }
    public function __invoke(string $v): Tracked {
        return new Tracked("ret_$v", $v);
    }
}

class MagicCb {
    public function __call(string $name, array $args): string {
        return "mcall:$name:" . $args[0];
    }
    public static function __callStatic(string $name, array $args): string {
        return "mstatic:$name:" . $args[0];
    }
}

echo "-- callback forms\n";
var_dump(
    filter_var("abc", FILTER_CALLBACK, ["options" => "strtoupper"]),
    filter_var("abc", FILTER_CALLBACK, ["options" => "\\strtoupper"]),
    filter_var(["a", ["b"]], FILTER_CALLBACK, ["options" => "strtoupper"]),
    filter_var("abc", FILTER_CALLBACK, ["options" => fn($v) => [$v, strlen($v)]]),
    filter_var("abc", FILTER_CALLBACK, ["options" => function ($v) { return null; }]),
    filter_var(12, FILTER_CALLBACK, ["options" => fn($v) => var_export($v, true)]),
    filter_var("abc", FILTER_CALLBACK, ["options" => "strtoupper", "flags" => FILTER_REQUIRE_SCALAR]),
    filter_var(["abc"], FILTER_CALLBACK, ["options" => "strtoupper", "flags" => FILTER_REQUIRE_SCALAR]),
    filter_var("ab", FILTER_CALLBACK, ["options" => "CbHost::twice"]),
    filter_var("ab", FILTER_CALLBACK, ["options" => "\\CbHost::twice"]),
    filter_var("ab", FILTER_CALLBACK, ["options" => ["CbHost", "twice"]]),
    filter_var("ab", FILTER_CALLBACK, ["options" => ["\\CbHost", "twice"]]),
    filter_var("ab", FILTER_CALLBACK, ["options" => [new MagicCb(), "dyn"]]),
    filter_var("ab", FILTER_CALLBACK, ["options" => ["MagicCb", "sdyn"]]),
    filter_var("ab", FILTER_CALLBACK, ["options" => "MagicCb::sdyn"])
);

echo "-- callback invalid & throwing\n";
attempt(fn() => filter_var("abc", FILTER_CALLBACK));
attempt(fn() => filter_var("abc", FILTER_CALLBACK, ["options" => null]));
attempt(fn() => filter_var("abc", FILTER_CALLBACK, ["options" => "\\\\strtoupper"]));
attempt(fn() => filter_var("abc", FILTER_CALLBACK, ["options" => "no_such_function"]));
attempt(fn() => filter_var(["a", "b", "c"], FILTER_CALLBACK, ["options" => "no_such_function"]));
$seen = [];
attempt(function () use (&$seen) {
    return filter_var(["a", "b", "c"], FILTER_CALLBACK, ["options" => function ($v) use (&$seen) {
        $seen[] = $v;
        throw new LogicException("stop:$v");
    }]);
});
var_dump($seen);

echo "-- D17 callback receiver lifetime\n";
Tracked::$log = [];
$host = new CbHost("h1");
var_dump(filter_var("x", FILTER_CALLBACK, ["options" => [$host, "wrap"]]));
unset($host);
echo implode(",", Tracked::$log), "\n";

Tracked::$log = [];
CbHost::$ref = new CbHost("h2");
$valArr = [CbHost::$ref, "dropRef"];
var_dump(filter_var("z", FILTER_CALLBACK, ["options" => $valArr]));
Tracked::$log[] = "before_unset_valArr";
unset($valArr);
echo implode(",", Tracked::$log), "\n";

echo "-- D17 invokable callback returning destructibles & abandoning on throw\n";
Tracked::$log = [];
$inv = new CbHost("inv");
$res = filter_var(["p", "q"], FILTER_CALLBACK, ["options" => $inv]);
Tracked::$log[] = "have_res";
unset($res, $inv);
echo implode(",", Tracked::$log), "\n";

Tracked::$log = [];
attempt(function () {
    return filter_var(["ok1", "ok2", "boom"], FILTER_CALLBACK, ["options" => function ($v) {
        if ($v === "boom") {
            throw new RuntimeException("abort_after_two");
        }
        return new Tracked("part_$v", $v);
    }]);
});
echo implode(",", Tracked::$log), "\n";

echo "-- D17 options by reference mutated mid-array\n";
Tracked::$log = [];
$cb = function ($v) use (&$cb) {
    Tracked::$log[] = "cb1:$v";
    $cb = fn($w) => "cb2:$w";
    return "first:$v";
};
$opts = ["options" => &$cb];
var_dump(filter_var(["one", "two", "three"], FILTER_CALLBACK, $opts));
unset($opts, $cb);
echo implode(",", Tracked::$log), "\n";

echo "-- D17 Stringable & PlainObj conversions and destructor throws\n";
Tracked::$log = [];
var_dump(
    filter_var(new Tracked("t1", "99"), FILTER_VALIDATE_INT),
    filter_var(new PlainObj("p1"), FILTER_VALIDATE_INT),
    filter_var(new PlainObj("p2"), FILTER_VALIDATE_INT, FILTER_NULL_ON_FAILURE),
    filter_var(new PlainObj("p3"), FILTER_VALIDATE_INT, ["options" => ["default" => new Tracked("def1", "7")]])
);
echo implode(",", Tracked::$log), "\n";

Tracked::$log = [];
attempt(fn() => filter_var(["a" => new ThrowsToStr("ts1"), "b" => new ThrowsToStr("ts2")], FILTER_DEFAULT, FILTER_REQUIRE_ARRAY));
echo implode(",", Tracked::$log), "\n";

Tracked::$log = [];
attempt(fn() => filter_id(new Tracked("fid", "int", true)));
echo implode(",", Tracked::$log), "\n";

Tracked::$log = [];
attempt(fn() => filter_input(INPUT_SERVER, new Tracked("fin", "PHP_SELF", true), 99999));
echo implode(",", Tracked::$log), "\n";

echo "-- D17 element replacement destructor throw\n";
Tracked::$log = [];
$elem = new Tracked("el1", "123", true);
$box = [&$elem];
attempt(function () use (&$box) {
    return filter_var($box, FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY);
});
var_dump($elem, $box);
unset($box, $elem);
echo implode(",", Tracked::$log), "\n";
