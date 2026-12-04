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

echo "-- CLI filter_input, filter_input_array, filter_has_var\n";
$_GET["a"] = "1";
$_POST["b"] = "2";
$_COOKIE["c"] = "3";
$_SERVER["REQUEST_METHOD"] = "GET";
$_SERVER["PHP_SELF"] = "changed";
$_ENV["W4_MUTATED_ENV"] = "4";

foreach ([INPUT_GET, INPUT_POST, INPUT_COOKIE, INPUT_SERVER] as $type) {
    echo "-- type $type\n";
    var_dump(
        filter_has_var($type, "a"),
        filter_has_var($type, "PHP_SELF"),
        filter_input($type, "a"),
        filter_input($type, "a", FILTER_VALIDATE_INT, FILTER_NULL_ON_FAILURE),
        filter_input($type, "a", FILTER_VALIDATE_INT, ["options" => ["default" => 9]]),
        filter_input($type, "a", FILTER_VALIDATE_INT, ["flags" => FILTER_NULL_ON_FAILURE]),
        filter_input($type, "a", FILTER_VALIDATE_INT, ["options" => ["default" => 9], "flags" => FILTER_NULL_ON_FAILURE]),
        filter_input($type, "a", FILTER_VALIDATE_INT, ["options" => "x"])
    );
    $all = filter_input_array($type);
    var_dump(is_array($all) ? array_keys($all) : $all);
    $some = filter_input_array($type, ["PHP_SELF" => FILTER_DEFAULT, "nope" => FILTER_VALIDATE_INT]);
    var_dump($some);
    var_dump(filter_input_array($type, ["nope" => FILTER_DEFAULT], false));
}

echo "-- CLI INPUT_SERVER details\n";
var_dump(
    filter_input(INPUT_SERVER, "PHP_SELF"),
    filter_input(INPUT_SERVER, "SCRIPT_NAME"),
    filter_input(INPUT_SERVER, "SCRIPT_FILENAME"),
    filter_input(INPUT_SERVER, "PATH_TRANSLATED"),
    filter_input(INPUT_SERVER, "DOCUMENT_ROOT"),
    filter_input(INPUT_SERVER, "DOCUMENT_ROOT", FILTER_DEFAULT, FILTER_FLAG_EMPTY_STRING_NULL),
    filter_input(INPUT_SERVER, "REQUEST_METHOD"),
    filter_input(INPUT_SERVER, "argv"),
    filter_input(INPUT_SERVER, "REQUEST_TIME"),
    filter_has_var(INPUT_SERVER, "REQUEST_TIME"),
    filter_has_var(INPUT_SERVER, "PATH"),
    filter_input(INPUT_SERVER, "PHP_SELF", FILTER_VALIDATE_INT),
    filter_input(INPUT_SERVER, "PHP_SELF", FILTER_SANITIZE_NUMBER_INT, FILTER_FORCE_ARRAY),
    filter_input(INPUT_SERVER, "PHP_SELF", FILTER_DEFAULT, FILTER_REQUIRE_ARRAY),
    array_keys(filter_input_array(INPUT_SERVER, FILTER_UNSAFE_RAW)),
    $_SERVER["PHP_SELF"]
);

echo "-- CLI INPUT_ENV\n";
var_dump(
    filter_has_var(INPUT_ENV, "W4_MUTATED_ENV"),
    filter_input(INPUT_ENV, "W4_MUTATED_ENV"),
    is_array(filter_input_array(INPUT_ENV))
);

echo "-- missing input & argument errors\n";
attempt(fn() => filter_input(INPUT_GET, "a", FILTER_DEFAULT, FILTER_THROW_ON_FAILURE));
attempt(fn() => filter_input(INPUT_GET, "a\0b", FILTER_DEFAULT, ["flags" => FILTER_THROW_ON_FAILURE, "options" => ["default" => 1]]));
attempt(fn() => filter_input(INPUT_GET, "a", FILTER_DEFAULT, FILTER_THROW_ON_FAILURE | FILTER_NULL_ON_FAILURE));
attempt(fn() => filter_input(INPUT_SERVER, "nope", FILTER_DEFAULT, FILTER_THROW_ON_FAILURE));
attempt(fn() => filter_input(INPUT_SERVER, "PHP_SELF", FILTER_VALIDATE_INT, FILTER_THROW_ON_FAILURE));
attempt(fn() => filter_input(INPUT_GET, "a", 12345));
attempt(fn() => filter_input_array(INPUT_GET, 12345));
attempt(fn() => filter_input(3, "a"));
attempt(fn() => filter_input(99, "a"));
attempt(fn() => filter_has_var(-1, "a"));
attempt(fn() => filter_input_array(6));
attempt(fn() => filter_input_array(3, 12345));
attempt(fn() => filter_input());
attempt(fn() => filter_input(INPUT_GET));
attempt(fn() => filter_has_var(INPUT_GET));
attempt(fn() => filter_input("x", "a"));
attempt(fn() => filter_input(INPUT_GET, []));
attempt(fn() => filter_input(INPUT_SERVER, null));
attempt(fn() => filter_input_array(INPUT_SERVER, ["PHP_SELF" => FILTER_DEFAULT], []));
attempt(fn() => filter_input_array(INPUT_SERVER, [1 => FILTER_DEFAULT]));
var_dump(filter_has_var(INPUT_SERVER, 1), filter_input(INPUT_SERVER, 1.0));

echo "-- named & edge arguments\n";
var_dump(
    call_user_func_array("filter_var", ["options" => ["options" => ["min_range" => 10]], "value" => "25", "filter" => FILTER_VALIDATE_INT]),
    call_user_func_array("filter_var", ["value" => "hello", "options" => FILTER_FORCE_ARRAY]),
    call_user_func_array("filter_var_array", ["add_empty" => false, "array" => ["k" => "7"], "options" => ["k" => FILTER_VALIDATE_INT, "m" => FILTER_VALIDATE_INT]])
);
attempt(fn() => filter_var());
attempt(fn() => filter_var("1", FILTER_VALIDATE_INT, 0, 1));
attempt(fn() => filter_var("1", "abc"));
attempt(fn() => filter_var("1", "257"));
attempt(fn() => filter_var("1", " 257 "));
attempt(fn() => filter_var("1", 257.0));
attempt(fn() => filter_var("1", 257.5));
attempt(fn() => filter_var("1", "257.5"));
attempt(fn() => filter_var("1", 1e30));
attempt(fn() => filter_var("1", null));
attempt(fn() => filter_var("1", FILTER_VALIDATE_INT, null));
attempt(fn() => filter_var("1", FILTER_VALIDATE_INT, "x"));
attempt(fn() => filter_var("1", FILTER_VALIDATE_INT, new Plain()));
attempt(fn() => filter_var("1", true));
attempt(fn() => filter_var("1", 9999));
attempt(fn() => filter_var("1", -1));
attempt(fn() => filter_var("x", FILTER_VALIDATE_INT, ["flags" => new Plain()]));
attempt(fn() => filter_var("1", FILTER_VALIDATE_INT, ["options" => ["min_range" => new Plain()]]));
attempt(fn() => filter_var("1", FILTER_VALIDATE_FLOAT, ["options" => ["max_range" => new Plain()]]));
