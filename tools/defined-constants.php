<?php
// Exports the reference php-cli's predefined constants (get_defined_constants()) for B1's get_defined_constants():
// one line per constant in the engine's order (EG(zend_constants)), only those of the extensions B1 loads.
// Usage (the reference image with mysqli, PHP 8.5.13):
//   docker run --rm -v "$PWD/tools:/t" w3-3b-php-mysqli:8.5 php /t/defined-constants.php \
//       > php-core/src/main/resources/pl/codeloom/php/core/defined-constants.txt
// Line: category TAB name TAB type TAB value; type i (int), d (float, IEEE-754 bits as hex, big-endian),
// s (string, base64; - when empty), b (bool 0/1), n (null), r (resource: STDIN, STDOUT, STDERR).

// B1CoreBuiltins.EXTENSIONS (lower case)
$keep = ['core', 'standard', 'pcre', 'json', 'ctype', 'date', 'hash', 'spl', 'mbstring', 'reflection', 'mysqli', 'pdo',
    'pdo_mysql', 'pdo_sqlite', 'curl', 'random', 'libxml', 'dom', 'simplexml', 'filter', 'mysqlnd', 'zlib', 'openssl',
    'session'];
$category = [];
foreach (get_defined_constants(true) as $cat => $list) {
    foreach ($list as $name => $value) {
        $category[$name] = $cat;
    }
}
echo "# PHP ", PHP_VERSION, " get_defined_constants(), the extensions B1 loads (tools/defined-constants.php)\n";
foreach (get_defined_constants() as $name => $v) {
    $cat = $category[$name];
    if (!in_array(strtolower($cat), $keep, true)) {
        continue;
    }
    if (is_int($v)) $e = "i\t$v";
    elseif (is_float($v)) $e = "d\t" . bin2hex(pack('E', $v));
    elseif (is_string($v)) $e = "s\t" . ($v === '' ? '-' : base64_encode($v));
    elseif (is_bool($v)) $e = "b\t" . ($v ? 1 : 0);
    elseif (is_null($v)) $e = "n\t-";
    elseif (is_resource($v)) $e = "r\t-";
    else throw new Error("unexpected value of $name");
    echo "$cat\t$name\t$e\n";
}
