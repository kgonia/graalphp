<?php
// pack() and unpack() as ext/standard/pack.c: every code (strings, hex, 8- to 64-bit integers in both byte
// orders, floats and doubles, NUL bytes, back-up and absolute positions), repeaters and '*', named unpack keys
// and their numbering, the offset argument, and the warnings, ValueErrors and integer overflow checks.
function attempt($f) {
    try {
        try {
            try {
                return $f();
            } catch (ArgumentCountError $e) { echo "ArgumentCountError: ", $e->getMessage(), "\n"; }
        } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
    } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
    return null;
}
function hex($f) {
    $r = attempt($f);
    echo $r === null ? "-" : bin2hex($r), "\n";
}

echo "-- pack\n";
hex(fn() => pack("H3X5", "zzz"));
hex(fn() => pack("a4294967295", "abc"));
hex(fn() => pack("a2147483648", "abc"));
hex(fn() => pack("a21474836480", "abc"));
hex(fn() => pack("x2147483647x"));
hex(fn() => pack("X*@*x*"));
hex(fn() => pack("nvc*", 0x1234, 0x5678, 65, 66, -1, 256));
hex(fn() => pack("Z*Z5a3A3Z1Z0", "ab", "cdefgh", "x", "y", "q", "r"));
hex(fn() => pack("a*A*a0A0", "a\0", "b ", "c", "d"));
hex(fn() => pack("h*H*h3H1h0", "abc", "abc", "1f", "f", "e"));
hex(fn() => pack("H*", "0123456789abcdefABCDEF"));
hex(fn() => pack("H*", "xyz"));
hex(fn() => pack("q", -1) . pack("Q", PHP_INT_MAX) . pack("J", PHP_INT_MIN) . pack("P", 1));
hex(fn() => pack("sSlLiI", -2, 65535, -3, 4294967295, -4, 4294967294));
hex(fn() => pack("NV", 0x01020304, 0x01020304));
hex(fn() => pack("n2v*", 1, 2, 3, 4, 5));
hex(fn() => pack("e", 1.5) . pack("E", 1.5) . pack("g", 1.5) . pack("G", 1.5) . pack("d", -0.0) . pack("f", 0.1));
hex(fn() => pack("d*", INF, -INF, 1e308, 5e-324));
hex(fn() => pack("f", 1e40) . pack("g", -1e-50));
hex(fn() => pack("C", "12abc") . pack("C", "") . pack("n", 1.9) . pack("N", true) . pack("C", null) . pack("c", [1]) . pack("c", []));
hex(fn() => pack("d", "1.5") . pack("f", "x"));
hex(fn() => pack("A5a5Z5", 12, 3.5, true));
hex(fn() => pack("@4X10a2", "ab"));
hex(fn() => pack("a2@1a1", "xy", "z"));
hex(fn() => pack("x3X2x", 0));
hex(fn() => pack(""));
hex(fn() => pack("y"));
hex(fn() => pack("a"));
hex(fn() => pack("N2", 1));
hex(fn() => pack("N", 1, 2, 3));
hex(fn() => pack("C*"));
hex(fn() => pack("a*"));
hex(fn() => pack("N2147483647", 1));
hex(fn() => pack("a1073741824Na1073741824", "a", 1, "b"));
hex(fn() => pack("N1073741824", 1));
hex(fn() => pack());
hex(fn() => pack([], 1));

echo "-- unpack\n";
var_dump(unpack("c2chars/nint", "\x04\x00\xa0\x00"));
var_dump(unpack("a*", "abc\0\0"));
var_dump(unpack("A*x/Z*y", "ab \0\t"));
var_dump(unpack("A*", " \t\r\n\0"), unpack("Z*", "\0abc"), unpack("a2x/a*y", "abcde"));
var_dump(unpack("H*", "\x12\xab"));
var_dump(unpack("h3", "\x12\xab"));
var_dump(unpack("H5", "\x12\xab"), unpack("H*h/H0g", "\x01"));
var_dump(unpack("X", "abc"));
var_dump(unpack("CX2C", "abc"));
var_dump(unpack("Ca/X/Cb", "abc"));
var_dump(unpack("Ca/X2/Cb", "abc"));
var_dump(unpack("C@1C", "abc"));
var_dump(unpack("Ca/@1/Cb/@0/Cc", "abc"));
var_dump(unpack("C@5C", "abc"));
var_dump(unpack("Ca/@5/Cb", "abc"));
var_dump(unpack("X*C", "abc"));
var_dump(unpack("@*C", "abc"));
var_dump(unpack("C*", "abc"));
var_dump(unpack("C*n/C*m", "abc"));
var_dump(unpack("N", "ab"));
var_dump(unpack("C2a/C2b", "abc"));
var_dump(unpack("C", "abc", 2));
var_dump(unpack("C*", "abc", 3));
var_dump(attempt(fn() => unpack("C", "abc", 4)));
var_dump(attempt(fn() => unpack("C", "abc", -1)));
var_dump(attempt(fn() => unpack("y", "abc")));
var_dump(attempt(fn() => unpack("H2147483647", "abc")));
var_dump(unpack("C99999999999", "abc"));
var_dump(unpack("C2147483647", "abc"));
var_dump(unpack("q", pack("q", -2)), unpack("Q", pack("Q", -2)), unpack("J", pack("J", 3)), unpack("P", pack("P", 3)));
var_dump(unpack("e", pack("e", 1.5)), unpack("E", pack("E", -2.5)), unpack("g", pack("g", 0.1)), unpack("G", pack("G", 0.5)), unpack("f", pack("f", 0.1)), unpack("d", pack("d", 0.1)));
var_dump(unpack("C0", "abc"), unpack("a0", "abc"));
var_dump(unpack("C3", "abc"), unpack("Cname/C3", "abc"));
var_dump(unpack("C1/C1", "ab"));
var_dump(unpack("C1x/C1y", "ab"));
var_dump(unpack("s", "\xff\xff"), unpack("S", "\xff\xff"), unpack("l", "\xff\xff\xff\xff"), unpack("i", "\xfe\xff\xff\xff"), unpack("I", "\xfe\xff\xff\xff"), unpack("L", "\xfe\xff\xff\xff"), unpack("c", "\x80"));
var_dump(unpack("n", "\x01\x02"), unpack("v", "\x01\x02"), unpack("N", "\x01\x02\x03\x04"), unpack("V", "\x01\x02\x03\x04"));
var_dump(unpack("C1", "ab"), unpack("Cfoo", "ab"), unpack("C2foo", "ab"));
var_dump(unpack("C2" . str_repeat("n", 250), "ab"));
var_dump(unpack("x", "ab"), unpack("x5", "ab"), unpack("x*", "ab"));
var_dump(unpack("C/X2", "ab"));
var_dump(unpack("H", "\xff"), unpack("H0", "\xff"), unpack("h1", "\xff"));
var_dump(unpack("C12", "ab"), unpack("C1/N", "abc"));
var_dump(unpack("C", ""), unpack("a*", ""), unpack("", "abc"));
var_dump(unpack("C", 5), attempt(fn() => unpack(12, "ab")));
var_dump(attempt(fn() => unpack("C", [])));
var_dump(attempt(fn() => unpack("C")));

class S { public $s; function __construct($s) { $this->s = $s; } function __toString(): string { echo "[tostring {$this->s}]"; return $this->s; } }
hex(fn() => pack("a*", new S("xyz")));
hex(fn() => pack("A2", new S("xyz")));
hex(fn() => pack("H*h3", new S("abc"), new S("def")));
hex(fn() => pack("N", new S("1")));
hex(fn() => pack("d", new S("2")));
hex(fn() => pack(new S("n"), 258));
var_dump(unpack(new S("C"), new S("A")));
echo "done\n";
