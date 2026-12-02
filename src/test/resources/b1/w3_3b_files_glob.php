<?php
// glob() as php_glob (W3-3b Slice 3): PHP passes no errfunc, so GLOB_ERR never fails on a directory it can't
// read; '[!' or '[^' negates and an unclosed or memberless bracket is an ordinary character; GLOB_BRACE expands as
// globexp1/globexp2 ("{}" alone is literal, an empty alternative is allowed, an unbalanced brace globs only what
// comes before it). The backslash cases (protected characters) are in W3ExtensionsTest: PHP for Windows reads a
// backslash as a separator.
$dir = sys_get_temp_dir() . '/w3_3b_glob';
mkdir($dir);
chdir($dir);
foreach (['[!]', 'a', '{x}', 'b,c', 'ab', '^', '!', '[!a', '[]', '}'] as $name) {
    touch($name);
}
mkdir('d');
var_dump(glob('missing/*', GLOB_ERR), glob('missing/*'), glob('a/*', GLOB_ERR));
foreach (['[!]', '[^a]', '[!a]', '[!a', '[]', '[]]', '[!]]', '[a-]', '[!-b]', '*[!a-z]*'] as $pattern) {
    echo "$pattern: ", json_encode(glob($pattern)), "\n";
}
foreach (['a{}b', '{}', '{a,[}]}', '{a,b}{,c}', 'a{b', '{a,b', 'x{a,b}}', '{a,{b,c}}', '{[a,b]}', '{[a,}', '{,a}'] as $pattern) {
    echo "$pattern: ", json_encode(glob($pattern, GLOB_BRACE)), "\n";
}
var_dump(glob('', GLOB_NOCHECK), glob('{a,b', GLOB_BRACE | GLOB_NOCHECK));
foreach (glob('{*,.[!.]*}', GLOB_BRACE) as $name) {
    is_dir($name) ? rmdir($name) : unlink($name);
}
chdir('..');
var_dump(rmdir($dir));
