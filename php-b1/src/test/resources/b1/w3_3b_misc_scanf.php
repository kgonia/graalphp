<?php
// sscanf(): php-src's scanf.c (ValidateFormat, php_sscanf_internal): every conversion (%d %i %o %x %u %f %e %g
// %s %c %[...] %n), widths, suppression, %n$ positions, size modifiers, the format's ValueErrors, the
// return-array form (null when the string ends first) and the by-reference form (the count, -1 when it ends first).
function t($s, $f) {
    try {
        var_dump(sscanf($s, $f));
    } catch (ValueError $e) {
        echo "ValueError: ", $e->getMessage(), "\n";
    }
}
t("age: 25 name: Bob", "age: %d name: %s");
t("12 apples", "%d %s %s");
t("", "%d");
t("", "%s%d");
t("abc", "%d");
t("0x1F 077 -12 +5", "%x %o %d %i");
t("0x1F 077 0 -0x10 0X1f", "%i %i %i %i %i");
t("18446744073709551615 -1 18446744073709551616", "%u %u %u");
t("99999999999999999999 -99999999999999999999", "%d %d");
t("3.14 -2.5e3 1e 1.5e+ .5", "%f %e %g %f %f");
t("1.5E2x 2e-3 -.0", "%E%s %f %f");
t("hello world", "%5s%s");
t("hello", "%c%c%3c");
t(" a b", "%c%c%c");
t("abc123def", "%[a-z]%[0-9]%[^0-9]");
t("a-b]c", "%[]a-]%c");
t("xyz", "%[^]");
t("a-z", "%[-a]%s");
t("abc", "%*s%n");
t("12 34", "%2\$d %1\$d");
t("12 34", "%1\$d %d");
t("12", "%3\$d");
t("1 2", "%d %1\$d");
t("1", "%z");
t("1", "%");
t("1", "%[abc");
t("1", "%[^");
t("1", "%[]");
t("ab", "%s%%");
t("a%b", "%c%%%c");
t("a%b", "%c%%%%c");
t("12abc", "%2d%s");
t("  12", "%d");
t("x", "x%d");
t("x", "y%d");
t("1 2 3", "%d %*d %d");
t("1,2", "%d,%d");
t("1;2", "%d,%d");
t("abc", "%ld %hd %Ld");
t("12", "%n%d%n");
t("-", "%d");
t("+", "%d");
t("0x", "%x");
t("0x", "%i");
t("0xg", "%x%s");
t("08", "%i");
t("09", "%o%s");
t("1e5", "%d%s");
t("12 ab", "%d%n%s");
t("1 2", "%1\$d %1\$d");
t("1 2", "%2\$d");
t("abc\0def", "%s%s");
t("abc", "%s\0%s");
t("4294967296 2147483648", "%d %d");
t(str_repeat("1", 70), "%d%s");
t("1.5e3x", "%2f%s");
t("-0x1f", "%x");
t("0X1f 0x", "%x%s");
t("1.", "%f");
t(".", "%f");
t("-.5", "%f");
t("abc", "%10c");
t("a b c", "%s %c%c");
t("abc", "%0s");
t("aBc", "%[A-Z]");
t("az", "%[z-a]");
t("-x", "%[a-]");
t("ab", "%1\$s %s");
t("1", "%256\$d");
t("1", "%255\$d");
t("1", "%*1\$d");
t("12", "%1d%1d");
t("tab\tsep\nnl", "%s %s %s");
t("x12", " x %d");
// sets of bytes past 0x7f (C's signed chars): the matches printed as hex
foreach ([["\xff\x80", "%[\x80-\xff]"], ["\xff\x80a", "%[^a]%s"], ["\x7f\x80", "%[\x7f-\x80]"], ["\x01\xfe", "%[\xfe-\x01]%s"]] as $case) {
    echo json_encode(array_map(fn($m) => $m === null ? null : bin2hex($m), sscanf($case[0], $case[1]))), "\n";
}

$n = sscanf("10 20 hello", "%d %d %s", $a, $b, $c);
var_dump($n, $a, $b, $c);
$n = sscanf("10", "%d %d", $a, $b);
var_dump($n, $a, $b);
$n = sscanf("", "%d", $a);
var_dump($n, $a);
$n = sscanf("x", "%d", $a);
var_dump($n, $a);
$n = sscanf("1 2", "%2\$d %1\$d", $a, $b);
var_dump($n, $a, $b);
$n = sscanf("7 abc 3.5", "%d %*s %f %n", $a, $b, $c);
var_dump($n, $a, $b, $c);
$n = sscanf("18446744073709551615", "%u", $a);
var_dump($n, $a);
$q = [1, 2];
$n = sscanf("5 6", "%d %d", $q[0], $q[1]);
var_dump($n, $q);
try { sscanf("1 2", "%d %d", $a); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { sscanf("1 2", "%d", $a, $b); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { sscanf("1 2", "%3\$d", $a, $b); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { sscanf("1 2", "%1\$d %1\$d", $a, $b); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { sscanf("1 2", "%1\$d", $a, $b); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(sscanf(12345, 12), sscanf(1.5, "%f"), sscanf(true, "%d"));
try { sscanf([], "%d"); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
class F { function __toString(): string { echo "[format]"; return "%s-%s"; } }
var_dump(sscanf("a b", new F()));
echo "done\n";
