<?php
// date_default_timezone_set() keeps the id up to its first NUL byte (php-src's DATEG(timezone) is a C string):
// what follows the NUL is neither checked nor kept, and every later date call uses the zone before it.
var_dump(date_default_timezone_set("UTC\0abc"));
var_dump(date_default_timezone_get());
echo date("Y-m-d e T", 0), "\n";
var_dump(date_default_timezone_set("Europe/Warsaw\0"));
var_dump(date_default_timezone_get());
echo date("Y-m-d H:i e T", 0), "\n";
var_dump(mktime(0, 0, 0, 7, 1, 2020), idate('Z', 1593554400));
var_dump(date_default_timezone_set("europe/warsaw\0Asia/Tokyo"));
var_dump(date_default_timezone_get());
echo date("Y-m-d H:i e", 0), "\n";
var_dump(date_default_timezone_set("Bad\0UTC"));
var_dump(date_default_timezone_get());
var_dump(date_default_timezone_set("\0UTC"));
var_dump(date_default_timezone_get());
var_dump(strtotime("2020-01-01 00:00"));
var_dump(getdate(0)['hours'], localtime(0, true)['tm_hour']);
