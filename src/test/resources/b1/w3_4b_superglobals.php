<?php
// $GLOBALS reads, writes, compound writes, isset/unset and references alias the globals themselves.
$counter = 1;
$list = ['a' => 1];

function bump() {
    $GLOBALS['counter']++;
    $GLOBALS['counter'] += 10;
    $GLOBALS['list']['b'] = 2;
    $GLOBALS['created'] = 'made in ' . __FUNCTION__;
    $name = 'dyn';
    $GLOBALS[$name . 'amic'] = [1, 2];
    $GLOBALS['dynamic'][] = 3;
    return isset($GLOBALS['counter']) ? $GLOBALS['counter'] : -1;
}
echo bump(), "\n";
var_dump($counter, $list, $created, $dynamic);

function probe() {
    var_dump(isset($GLOBALS['nope']), empty($GLOBALS['counter']), $GLOBALS['nope'] ?? 'default');
    var_dump(array_key_exists('counter', $GLOBALS), is_array($GLOBALS));
    echo $GLOBALS['missing'] ?? 'none', "\n";
    $x = $GLOBALS['undefined_one'];   // Warning: Undefined global variable
    var_dump($x);
}
probe();

function alias() {
    $ref = &$GLOBALS['counter'];
    $ref = 100;
    unset($GLOBALS['created']);
    $GLOBALS['list']['a'] .= 'x';
    unset($GLOBALS['list']['b']);
}
alias();
var_dump($counter, isset($created), $list);

// $GLOBALS is a read-only copy: changing the copy changes nothing
$copy = $GLOBALS;
$copy['counter'] = -5;
var_dump($counter);

// the superglobals are the same array in every scope
function server() {
    $_GET['from_function'] = 'yes';
    $_POST[] = 'posted';
    return [$_SERVER['argc'], $_SERVER['argv'][0] === $_SERVER['PHP_SELF'], is_int($_SERVER['REQUEST_TIME']),
        is_float($_SERVER['REQUEST_TIME_FLOAT']), $_SERVER['SCRIPT_NAME'] === $_SERVER['SCRIPT_FILENAME']];
}
var_dump(server());
var_dump($_GET, $_POST, $_COOKIE, $_FILES, $_REQUEST);
var_dump($argc, count($argv), $argv[0] === __FILE__);
$f = fn() => $_GET['from_function'] . '/' . count($_POST);
echo $f(), "\n";
$g = function () { return $_SERVER['argc'] + count($GLOBALS['argv']); };
echo $g(), "\n";
class Reader { function read() { return $_GET['from_function'] . ' ' . $GLOBALS['counter']; } }
echo (new Reader())->read(), "\n";
