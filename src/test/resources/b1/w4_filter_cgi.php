<?php
// Verified against PHP 8.5.13 HTTP SAPI (php -S) and B1RequestContext::installCgiRequest
$_GET["q"] = "mutated_get";
$_GET["arr"][] = "999";
$_POST["p"] = "mutated_post";
$_POST["ids"][] = "888";
$_COOKIE["c"] = "mutated_cookie";
$_SERVER["HTTP_X_CUSTOM"] = "mutated_server";
$_ENV["W4_CGI_ENV"] = "mutated_env";

var_dump(
    filter_has_var(INPUT_GET, "q"),
    filter_has_var(INPUT_GET, "missing"),
    filter_input(INPUT_GET, "q", FILTER_VALIDATE_INT),
    filter_input(INPUT_GET, "msg", FILTER_SANITIZE_SPECIAL_CHARS),
    filter_input(INPUT_GET, "arr", FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY),
    filter_input_array(INPUT_GET, [
        "q" => FILTER_VALIDATE_INT,
        "msg" => FILTER_SANITIZE_FULL_SPECIAL_CHARS,
        "arr" => ["filter" => FILTER_VALIDATE_INT, "flags" => FILTER_REQUIRE_ARRAY],
        "absent" => ["filter" => FILTER_VALIDATE_INT, "options" => ["default" => -1]],
    ]),
    filter_has_var(INPUT_POST, "p"),
    filter_input(INPUT_POST, "p", FILTER_SANITIZE_SPECIAL_CHARS),
    filter_input(INPUT_POST, "ids", FILTER_VALIDATE_INT, FILTER_REQUIRE_ARRAY),
    filter_input_array(INPUT_POST, [
        "p" => FILTER_UNSAFE_RAW,
        "ids" => ["filter" => FILTER_VALIDATE_INT, "flags" => FILTER_REQUIRE_ARRAY],
    ]),
    filter_has_var(INPUT_COOKIE, "c"),
    filter_input(INPUT_COOKIE, "c"),
    filter_input(INPUT_COOKIE, "enc"),
    filter_input_array(INPUT_COOKIE),
    filter_has_var(INPUT_SERVER, "HTTP_X_CUSTOM"),
    filter_input(INPUT_SERVER, "HTTP_X_CUSTOM"),
    filter_has_var(INPUT_SERVER, "REQUEST_TIME"),
    filter_has_var(INPUT_ENV, "W4_CGI_ENV"),
    filter_input(INPUT_ENV, "W4_CGI_ENV"),
    $_GET["q"],
    $_POST["p"],
    $_COOKIE["c"],
    $_SERVER["HTTP_X_CUSTOM"],
    $_ENV["W4_CGI_ENV"]
);
