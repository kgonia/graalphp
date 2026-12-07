<?php
// W5-7 R1: a cookie lifetime or cache_expire past what java.time formats starts the session (P1-3)
ini_set('session.save_path', sys_get_temp_dir());
ini_set('session.cookie_lifetime', '999999999999999999');
ini_set('session.cache_expire', '999999999999999999');
ini_set('session.cache_limiter', 'public');
$ok = session_start();
session_destroy();
ini_set('session.cookie_lifetime', '9223371000000000000');
ini_set('session.cache_expire', '153722867280912931');
$ok2 = session_start();
session_destroy();
var_dump($ok, $ok2, ini_get('session.cookie_lifetime'), ini_get('session.cache_expire'));
