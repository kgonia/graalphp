<?php
class K { static function st() { return include __DIR__.'/w3_4b_include/nothis.php'; } }
function plain() { return include __DIR__.'/w3_4b_include/nothis.php'; }
echo K::st(), "\n", plain(), "\n";
try { include ''; } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
