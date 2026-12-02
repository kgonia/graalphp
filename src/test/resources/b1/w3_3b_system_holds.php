<?php
// setlocale(LC_CTYPE) decides whether the CSV parsers read a UTF-8 character whole; and settype(), strtok() and
// setlocale() keep their arguments alive (as php-src's frame does) while PHP code their conversions run (a
// __toString, a deprecation's output handler) clears the variables they came from.

echo "-- LC_CTYPE and the CSV parsers\n";
function csv($line) { return bin2hex(implode('|', str_getcsv($line, "\xA9", '"', ''))); }
echo setlocale(LC_CTYPE, 0), ' ', csv("a\xC3\xA9b"), "\n";
echo setlocale(LC_CTYPE, 'C'), ' ', csv("a\xC3\xA9b"), "\n";
$file = tempnam(sys_get_temp_dir(), 'csv');
file_put_contents($file, "x\xC3\xA9y\n");
$h = fopen($file, 'r');
echo bin2hex(implode('|', fgetcsv($h, null, "\xA9", '"', ''))), "\n";
fclose($h);
echo setlocale(LC_ALL, 'C.UTF-8'), ' ', csv("a\xC3\xA9b"), "\n";
$h = fopen($file, 'r');
echo bin2hex(implode('|', fgetcsv($h, null, "\xA9", '"', ''))), "\n";
fclose($h);
unlink($file);

class Gone {
    public $name;
    function __construct($name) { $this->name = $name; }
    function __destruct() { echo "[{$this->name} gone]"; }
}

echo "-- settype() whose type's __toString unsets the variable\n";
$holder = ['v' => new Gone('value')];
class BoolType {
    function __toString() {
        global $holder;
        unset($holder['v']);
        echo "[unset]";
        return 'bool';
    }
}
var_dump(settype($holder['v'], new BoolType()));
var_dump($holder);
$number = '12abc';
class IntType { function __toString() { return 'int'; } }
var_dump(settype($number, new IntType()), $number);

echo "-- strtok() whose string's __toString drops the token object\n";
class Token {
    function __toString() { echo "[token]"; return ' '; }
    function __destruct() { echo "[token gone]"; }
}
class Text {
    function __toString() {
        global $token;
        $token = null;
        echo "[text]";
        return 'one two';
    }
}
$token = new Token();
var_dump(strtok(new Text(), $token));
var_dump(strtok(' '));

echo "-- setlocale() whose category's deprecation runs a handler that drops the locale\n";
class Locale {
    function __toString() { echo "[locale]"; return 'C'; }
    function __destruct() { echo "[locale gone]"; }
}
$locale = new Locale();
ob_start(function ($buffer) {
    global $locale;
    $locale = null;
    return $buffer;
}, 1);
$result = setlocale(LC_CTYPE + 0.5, $locale);
ob_end_flush();
echo "\n";
var_dump($result);
echo setlocale(LC_ALL, 'C.UTF-8'), "\n";
echo "done\n";
