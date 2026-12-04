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

class Plain {}

echo "-- options & array flags\n";
var_dump(filter_var("on", 0, ["filter" => FILTER_VALIDATE_BOOL]));
var_dump(
    filter_var("5", FILTER_VALIDATE_INT, ["filter" => FILTER_VALIDATE_BOOL]),
    filter_var("on", FILTER_DEFAULT, ["filter" => FILTER_VALIDATE_BOOL]),
    filter_var("x", FILTER_VALIDATE_INT, ["flags" => FILTER_NULL_ON_FAILURE]),
    filter_var("x", FILTER_VALIDATE_INT, ["options" => "not an array", "flags" => FILTER_NULL_ON_FAILURE]),
    filter_var(["1", ["2", "x"]], FILTER_VALIDATE_INT, ["flags" => FILTER_REQUIRE_ARRAY | FILTER_NULL_ON_FAILURE]),
    filter_var("1", FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY),
    filter_var("1", FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY | FILTER_NULL_ON_FAILURE),
    filter_var(["1"], FILTER_VALIDATE_INT),
    filter_var(["1"], FILTER_VALIDATE_INT, FILTER_NULL_ON_FAILURE),
    filter_var(["1"], FILTER_VALIDATE_INT, FILTER_FORCE_ARRAY),
    filter_var("1", FILTER_VALIDATE_INT, FILTER_FORCE_ARRAY),
    filter_var("x", FILTER_VALIDATE_INT, FILTER_FORCE_ARRAY | FILTER_NULL_ON_FAILURE),
    filter_var([], FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY),
    filter_var(["a" => ["b" => ["c" => " 3 "]]], FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY),
    filter_var("x", 0x0200),
    filter_var("x", 0x0100),
    filter_var("x", 0x0209)
);

echo "-- references & cyclic arrays\n";
$x = "5";
$y = ["7"];
$with = [&$x, "6", "n" => &$y];
var_dump(filter_var($with, FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY), $x, $y, $with);
unset($x, $y, $with);

$self = null;
$self = ["9", &$self];
$filteredSelf = filter_var($self, FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY);
var_dump(count($filteredSelf), $filteredSelf[0], $self[0]);
unset($self, $filteredSelf);

$def = ["v" => ["filter" => FILTER_VALIDATE_INT]];
$f = FILTER_VALIDATE_INT;
var_dump(filter_var_array(["v" => "8", "w" => "x"], ["v" => &$f, "w" => &$def["v"]]));
unset($def, $f);

echo "-- filter_var_array\n";
$data = [
    "id" => "42",
    "email" => "a@example.com",
    "bad" => "x",
    "list" => ["1", "2", "z"],
    "url" => "http://e.com",
    "flag" => "yes",
    5 => "five",
    "nested" => ["a" => ["b" => "7"]],
];
var_dump(filter_var_array($data, [
    "id" => FILTER_VALIDATE_INT,
    "email" => ["filter" => FILTER_VALIDATE_EMAIL],
    "bad" => ["filter" => FILTER_VALIDATE_INT, "options" => ["default" => -1]],
    "list" => ["filter" => FILTER_VALIDATE_INT, "flags" => FILTER_REQUIRE_ARRAY],
    "url" => ["filter" => FILTER_VALIDATE_URL, "flags" => FILTER_FORCE_ARRAY],
    "flag" => ["filter" => FILTER_VALIDATE_BOOL, "flags" => FILTER_NULL_ON_FAILURE],
    "missing" => FILTER_VALIDATE_INT,
    "nested" => ["flags" => FILTER_REQUIRE_ARRAY],
    "scalar-list" => [],
]));
var_dump(
    filter_var_array($data, ["id" => FILTER_VALIDATE_INT, "missing" => FILTER_DEFAULT], false),
    filter_var_array($data, FILTER_VALIDATE_INT),
    filter_var_array([], FILTER_VALIDATE_INT),
    filter_var_array(["list" => ["1"]], ["list" => FILTER_VALIDATE_INT]),
    filter_var_array(["a" => "1"], ["a" => "257"]),
    filter_var_array(["a" => "1"], ["a" => ["filter" => FILTER_CALLBACK, "options" => "strrev", "flags" => 0]])
);
var_dump(filter_var_array(["a" => "1"], ["a" => 12345]));
var_dump(filter_var_array(["a" => "1"], ["a" => new Plain()]));
var_dump(filter_var_array(["a" => "1"], 12345));
attempt(fn() => filter_var_array(["a" => "1"], [5 => FILTER_VALIDATE_INT]));
attempt(fn() => filter_var_array(["a" => "1"], ["" => FILTER_VALIDATE_INT]));
attempt(fn() => filter_var_array(["a" => "1", "b" => "2"], ["a" => FILTER_VALIDATE_INT, 0 => FILTER_VALIDATE_INT]));
attempt(fn() => filter_var_array(["a" => "x", "b" => "y"], [
    "a" => ["filter" => FILTER_VALIDATE_INT, "flags" => FILTER_THROW_ON_FAILURE],
    "b" => ["filter" => FILTER_VALIDATE_INT, "flags" => FILTER_THROW_ON_FAILURE],
]));
attempt(fn() => filter_var_array(["a" => "x"], ["a" => ["flags" => FILTER_THROW_ON_FAILURE | FILTER_NULL_ON_FAILURE]]));
attempt(fn() => filter_var_array("x"));
attempt(fn() => filter_var_array(["a" => "1"], "abc"));
attempt(fn() => filter_var_array(["a" => "1"], FILTER_DEFAULT, []));
var_dump(filter_var_array(["a" => "1"], FILTER_DEFAULT, 0), filter_var_array(["a" => "1"], ["b" => 0], "0"));
