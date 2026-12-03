<?php
// @ lowers error_reporting to the fatal levels for its operand, then restores it.
echo error_reporting(), "\n";
$v = @$undefined;
var_dump($v);
$arr = [];
echo @$arr['missing'] ?? 'coalesced', "\n";
$x = @$arr['missing'];
var_dump($x, error_get_last()['message']);
echo @error_reporting(), "\n";
echo error_reporting(), "\n";

function noisy() { echo 'inside: ', error_reporting(), "\n"; return $undefinedInside; }
var_dump(@noisy());
var_dump(@(@noisy()));
echo error_reporting(), "\n";

// a throw out of @ restores error_reporting when it is caught
function thrower() { echo 'thrower: ', error_reporting(), "\n"; throw new RuntimeException('out'); }
try { @thrower(); } catch (RuntimeException $e) { echo 'caught: ', error_reporting(), "\n"; }
function deeper() { return @thrower(); }
try { deeper(); } catch (RuntimeException $e) { echo 'caught deeper: ', error_reporting(), "\n"; }
function catchesInside() {
    try { return @thrower(); } catch (RuntimeException $e) { return 'inner catch: ' . error_reporting(); }
}
echo @catchesInside(), "\n";
echo error_reporting(), "\n";

// changing error_reporting inside @ keeps the new value
@error_reporting(E_ALL & ~E_WARNING);
echo error_reporting(), "\n";
echo $stillUndefined ?? 'quiet', "\n";
echo $warnedOrNot;
error_reporting(E_ALL);
echo $nowWarned;

// a user error handler sees the silenced errors too, with the lowered level
set_error_handler(function ($no, $str) { echo "handler($no, $str) er=", error_reporting(), "\n"; return true; });
$y = @$silencedButHandled;
$z = $handledLoudly;
restore_error_handler();
echo "done\n";
