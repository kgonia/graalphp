<?php
namespace {
    define('N', null);
    define('F', false);
    define('ARR', [1, 2, [3, 'x']]);
    define('S', 'str');
    const C1 = 10;
    function readAll() { return [N, F, ARR, S, C1, PHP_EOL, DIRECTORY_SEPARATOR, PHP_INT_MAX, M_PI, PHP_SAPI]; }
    for ($i = 0; $i < 3; $i++) echo json_encode(readAll()), "\n";
    // a kept value is borrowed: changing a copy does not change the constant
    $a = ARR; $a[] = 9; $a[2][] = 'y'; echo json_encode(ARR), json_encode($a), "\n";
    $s = PHP_EOL; $s .= 'z'; echo json_encode([PHP_EOL, $s]), "\n";
    $t = S; $t .= '!'; $t[0] = 'X'; echo S, $t, "\n";
    // an undefined constant throws on every read
    for ($i = 0; $i < 3; $i++) { try { echo UNDEF_C; } catch (\Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } }
    // defined after a failing read
    function late() { return LATE; }
    try { late(); } catch (\Error $e) { echo $e->getMessage(), "\n"; }
    define('LATE', 'late!');
    echo late(), late(), "\n";
    // a redefinition warns and keeps the first value
    define('S', 'other');
    echo S, "\n";
    // #[\Deprecated] user constant: reported on every read
    #[\Deprecated("use NEW")]
    const OLD = 1;
    function old() { return OLD; }
    echo old(), old(), old(), "\n";
    // deprecated engine constant: reported on every read
    function fss() { return FILTER_SANITIZE_STRING; }
    echo fss(), fss(), "\n";
    function nulls() { return var_export([N, N, F], true); }
    echo nulls(), nulls(), "\n";
    echo defined('N') ? 'defN' : 'undefN', constant('ARR')[1], "\n";
}
namespace NS {
    \define('G', 'global');
    function f() { return G; }
    function q() { return \NS\G2; }
    echo f(), f(), "\n";
    try { q(); } catch (\Error $e) { echo $e->getMessage(), "\n"; }
    \define('NS\G2', 'ns2');
    echo q(), q(), "\n";
    function g() { return G; }
    function h() { return PHP_EOL === "\n" ? 'eol' : 'no'; }
    echo h(), h(), "\n";
    \define('NS\G', 'ns');
    echo g(), g(), "\n";
    function u() { return UNDEF_NS; }
    for ($i = 0; $i < 2; $i++) { try { u(); } catch (\Error $e) { echo $e->getMessage(), "\n"; } }
}
namespace Other {
    function fo() { return G; }
    echo fo(), "\n";
    \define('Other\G', 'other');
    function fo2() { return G; }
    echo fo2(), "\n";
}
