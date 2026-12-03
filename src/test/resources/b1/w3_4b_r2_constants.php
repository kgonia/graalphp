<?php
namespace Lib { const V = 'value'; }
namespace App {
    use const Lib\V;
    const DEBUG = 'debug';
    const F = namespace\DEBUG;
    \define('App\DEF', 'def');
    class C {
        const X = \Lib\V;
        const IMPORTED = V;
        const LOCAL = namespace\F;
        const DEFINED = \App\DEF;
        public $p = \Lib\V;
        public static $s = V;
        function param($v = \Lib\V) { static $s = \App\DEF; return $v . ':' . $s; }
    }
    $c = new C;
    echo C::X, ' ', C::IMPORTED, ' ', C::LOCAL, ' ', C::DEFINED, ' ', $c->p, ' ', C::$s, ' ', $c->param(), "\n";
}
