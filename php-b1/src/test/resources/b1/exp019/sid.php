<?php
function sid() { return SID; }
$r = [];
try { $r[] = sid(); } catch (Error $e) { $r[] = $e->getMessage(); }
$r[] = defined('SID');
@ini_set('session.use_cookies', '0');
@ini_set('session.use_only_cookies', '0');
@ini_set('session.save_path', __DIR__);
session_id('abc123');
$r[] = session_start();
$r[] = sid(); $r[] = sid();
session_write_close();
$r[] = sid();
$r[] = defined('SID');
var_dump($r);
for ($n = 0; $n < 2; $n++) var_dump(sid());
