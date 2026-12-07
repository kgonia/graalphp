<?php
file_put_contents("/tmp/w5_8_t.ini", "a=1\n[s]\nb=on\nc[]=x\nc[]=y\n");
var_dump(parse_ini_file("/tmp/w5_8_t.ini"));
var_dump(parse_ini_file("/tmp/w5_8_t.ini", true));
var_dump(parse_ini_file("/tmp/w5_8_t.ini", true, INI_SCANNER_TYPED));
var_dump(parse_ini_file("/tmp/nonexistent.ini"));
try { var_dump(parse_ini_file("")); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
var_dump(parse_ini_file("/tmp/w5_8_t.ini", false, 99));
try { var_dump(parse_ini_file("a\0b")); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
unlink("/tmp/w5_8_t.ini");
