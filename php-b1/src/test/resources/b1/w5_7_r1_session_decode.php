<?php
// W5-7 R1: php_serialize decodes "N;" as an empty session (P1-2)
ini_set('session.serialize_handler', 'php_serialize');
ini_set('session.save_path', sys_get_temp_dir());
ini_set('session.use_cookies', '0');
ini_set('session.cache_limiter', '');
var_dump(session_start());
$_SESSION['a'] = 1;
var_dump(session_decode("N;"));
var_dump($_SESSION);
var_dump(session_decode("i:5;"));
var_dump($_SESSION);
var_dump(session_decode("a:1:{s:1:\"k\";b:1;}"));
var_dump($_SESSION);
var_dump(session_decode("garbage"));
var_dump(session_status(), $_SESSION ?? 'unset');
var_dump(session_start());
var_dump(session_decode(""));
var_dump($_SESSION);
session_destroy();
ini_set('session.cookie_lifetime', '999999999999999999');
ini_set('session.use_cookies', '1');
ini_set('session.cache_expire', '999999999999999999');
ini_set('session.cache_limiter', 'public');
var_dump(session_start());
echo session_status(), "\n";
session_destroy();
