<?php
define('SID', 'mine');
function sid() { return SID; }
$r = [sid(), sid()];
@ini_set('session.use_cookies', '0');
@ini_set('session.use_only_cookies', '0');
@ini_set('session.save_path', __DIR__);
session_id('def456');
$r[] = session_start();
$r[] = sid(); $r[] = sid();
session_write_close();
$r[] = sid();
var_dump($r);
