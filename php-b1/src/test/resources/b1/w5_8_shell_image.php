<?php
for ($i = -1; $i <= 22; $i++) { echo $i, " ", image_type_to_mime_type($i), " ", var_export(image_type_to_extension($i), true), " ", var_export(image_type_to_extension($i, false), true), "\n"; }
$tests = ["abc", "a'b", "", "it's \"x\"", "a\xffb", "\xc3\xa9", "a b;c", "\xf0\x9f\x98\x80", "\xe0\x80\x80"];
foreach ($tests as $t) { echo bin2hex(escapeshellarg($t)), " ", bin2hex(escapeshellcmd($t)), "\n"; }
foreach (["echo 'a b' \"c d\" | x", "ls 'unclosed", "a\"b'c\"d'e", "#&;`|*?~<>^()[]{}\$\\n", "'\"", "\"'\"'"] as $t) echo bin2hex(escapeshellcmd($t)), " ", escapeshellcmd($t), "\n";
try { escapeshellarg("a\0b"); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { escapeshellcmd("a\0b"); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
echo gethostbyname("localhost"), " ", gethostbyname("256.1.1.1"), " ", gethostbyname("127.0.0.1"), "\n";
