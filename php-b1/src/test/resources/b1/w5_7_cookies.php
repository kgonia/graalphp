<?php
ob_start();
var_dump(function_exists('getallheaders'), function_exists('apache_request_headers'));
var_dump(setcookie('a', 'b c'));
var_dump(setrawcookie('r', 'x%20y', ['expires' => 1, 'path' => '/', 'samesite' => 'Lax', 'secure' => true, 'partitioned' => true]));
var_dump(setcookie('e', '', 0, '/p', 'example.com', true, true));
var_dump(headers_list());
$cases = [
    fn() => setcookie(''),
    fn() => setcookie('a=b'),
    fn() => setcookie("a\n"),
    fn() => setrawcookie('a', 'b c'),
    fn() => setcookie('a', 'b', ['path' => "/;x"]),
    fn() => setcookie('a', 'b', ['domain' => "x;y"]),
    fn() => setcookie('a', 'b', ['expires' => 253402300800]),
    fn() => setcookie('a', 'b', ['partitioned' => true]),
    fn() => setcookie('a', 'b', [5 => 1]),
    fn() => setcookie('a', 'b', ['bogus' => 1]),
    fn() => setcookie('a', 'b', [], '/'),
    fn() => setcookie('a', 'b', 'soon'),
];
foreach ($cases as $f) {
    try { var_dump($f()); } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
}
ob_end_flush();
echo "out\n";
var_dump(setcookie('late', 'v'), header('X-Late: 1'));
