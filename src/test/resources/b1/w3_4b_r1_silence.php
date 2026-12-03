<?php
function er() { return error_reporting(); }
function boom() { throw new Exception('boom'); }
function returning() { try { return @boom(); } finally { return er(); } }
echo json_encode([returning(), er()]), "\n";
try { try { @boom(); } finally { echo 'finally ', er(), "\n"; } } catch (Exception $e) { echo 'caught ', er(), "\n"; }
class SilentResult { function __destruct() { echo 'discard ', er(), "\n"; echo $hidden; } }
function mk() { return new SilentResult; }
@mk();
function gen() { try { @boom(); } finally { echo 'gen ', er(), "\n"; yield 1; } }
$g = gen(); try { $g->next(); } catch (Exception $e) { echo 'gen caught ', er(), "\n"; } unset($g);
$f = new Fiber(function () { try { @Fiber::suspend(); } finally { echo 'fiber ', er(), "\n"; } });
$f->start(); unset($f);
echo 'after ', er(), "\n";
