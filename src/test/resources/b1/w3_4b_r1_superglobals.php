<?php
function f() { return [isset($GLOBALS['_GET']),isset($GLOBALS['_SERVER']),array_key_exists('_POST',$GLOBALS)]; }
echo json_encode(f()), "\n";
echo json_encode(array_values(array_intersect(['_GET','_POST','_COOKIE','_FILES','_SERVER','_REQUEST','_ENV'],array_keys($GLOBALS)))), "\n";
echo gettype($GLOBALS['_COOKIE']), "\n";
var_dump(isset($_SERVER['PATH']) || isset($_SERVER['Path']));
