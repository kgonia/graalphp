<?php
// exp020 --mode=freeze request: every request starts from the bootstrap's statics, whatever the last one changed
function line() { return Cfg::$count . ' ' . Cfg::items() . ' ' . CfgChild::both(); }
echo line(), "\n";
Cfg::add('req');
CfgChild::bump();
echo line(), "\n";
Cfg::rotate('rotated');
$local = 1000;
Cfg::$count = &$local;
Cfg::add('ref');
echo $local, ' ', line(), "\n";
try { echo Cfg::$secret; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { echo Cfg::$items; } catch (Error $e) { echo $e->getMessage(), "\n"; }
class ReqOnly { public static $r = 'req-only'; public static function r() { return self::$r; } }
echo ReqOnly::r(), ReqOnly::$r, "\n";
