<?php
namespace App\Util;

use Exception as AO;
use function strtoupper as up;
use const PHP_EOL as NL;
use App\Models\{User, function make_user, const ROLE as R};

const VERSION = '1.2';
define('App\Util\LOOSE', 'loose');
define('App\Models\ROLE', 'admin');

function strlen($s) { return 'shadowed:' . \strlen($s); }
function helper() { return __FUNCTION__ . ' in ' . __NAMESPACE__; }

class Box {
    public function __construct(public $v) {}
    public function name() { return __CLASS__ . '::' . __FUNCTION__ . ' / ' . __METHOD__; }
}

echo __NAMESPACE__, NL;
echo helper(), "\n";
echo namespace\helper(), "\n";
echo \App\Util\helper(), "\n";
echo strlen('abc'), "\n";          // the namespaced function wins
echo \strlen('abc'), "\n";          // the global one
echo str_repeat('-', 3), "\n";      // falls back to the global function
echo up('upper'), "\n";
echo VERSION, ' ', \App\Util\VERSION, ' ', namespace\VERSION, "\n";
echo LOOSE, ' ', \APP\UTIL\LOOSE, "\n";
echo E_ALL, ' ', PHP_INT_SIZE, ' ', M_PI > 3 ? 'pi' : 'no', "\n"; // global constants by fallback
var_dump(defined('App\Util\VERSION'), defined('\App\Util\VERSION'), defined('VERSION'), constant('App\Util\VERSION'));
var_dump(function_exists('App\Util\helper'), function_exists('helper'));
$b = new Box(5);
echo get_class($b), ' ', Box::class, ' ', $b->name(), "\n";
var_dump($b instanceof Box, $b instanceof \App\Util\Box);
echo User::class, ' ', R, "\n";
var_dump(true, \true, null === \NULL);
$ao = new AO("boom");
echo get_class($ao), ' ', $ao->getMessage(), "\n";
$f = function () { return __FUNCTION__ . '|' . __NAMESPACE__; };
echo $f(), "\n";
echo (fn() => strlen('xy'))(), "\n";
try { make_user(); } catch (\Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
try { undefined_fn(); } catch (\Error $e) { echo $e->getMessage(), "\n"; }
try { echo \App\Util\MISSING; } catch (\Error $e) { echo $e->getMessage(), "\n"; }
