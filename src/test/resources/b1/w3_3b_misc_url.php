<?php
// parse_url() (php_url_parse_ex2: every component, the malformed URLs it refuses, the component argument),
// parse_str() (php_register_variable_ex: nested and appended keys, name mangling, max_input_vars,
// max_input_nesting_level, the C string's NUL), http_build_query() (nesting, objects' accessible properties,
// numeric prefixes, separators, both encodings, every scalar type) and the url(en|de)code family.
function attempt($f) {
    try {
        try {
            try {
                try {
                    return $f();
                } catch (ArgumentCountError $e) { echo "ArgumentCountError: ", $e->getMessage(), "\n"; }
            } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
        } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
    } catch (Error $e) { echo "Error: ", $e->getMessage(), "\n"; }
    return null;
}

echo "-- parse_url\n";
$urls = ['http://user:pass@www.example.com:8080/path/to?x=1&y=2#frag', '//example.com/p', '/just/path?q', 'mailto:a@b.c',
    'a.com:80', 'a.com:80/x', 'http://[::1]:80/x', 'http://[::1]/x', 'http://:80', 'http:///x', 'http://a:65536/', 'http://a:-1/',
    'file:///c:/x', 'FILE:///d:/y', 'file:///etc/passwd', 'x:', ':80', '?q#f', '#', '', 'http://a b/c', "http://a\x01b/\x7f",
    'http://h:8a/', 'h:123456', 'http://user@:80', 'http://@h', 'http://h?', 'http://h#', 'http://h/?#', 'urn:isbn:0451450523',
    'http://h:0/', 'http://h:/p', 'javascript:alert(1)', 'http:a', 'http:/a', 'https://a.b/c:d', '/a:b', 'a:/b', 'a:1/b',
    '//:80', 'http://h:12345678/', 'http://u:p:q@h/', 'http://a@b@c/', 'http://h:80:90/', 'ht~tp://h/', 'http://h/a#b?c',
    'http://h/a?b#c?d', '//h:99', 'x://h:099999', "\0http://h/", 'http://h/' . str_repeat('x', 20), 'C:\\dir\\file',
    'h:65535', 'h:00080', 'http://h: 80/', 'a:b@c'];
foreach ($urls as $u) {
    echo json_encode($u), " => ", json_encode(parse_url($u)), "\n";
}
foreach ([-1, 0, 1, 2, 3, 4, 5, 6, 7, -5, PHP_URL_HOST] as $c) {
    echo $c, ": ", json_encode(parse_url('http://u:p@h:9/p?q#f', $c)), " ", json_encode(parse_url('/p', $c)), "\n";
}
attempt(fn() => parse_url('http://h', 8));
var_dump(parse_url('http://a:-1/', 99));
var_dump(parse_url(123), parse_url('1.5', '2'));
attempt(fn() => parse_url([]));
attempt(fn() => parse_url('h', 'x'));

echo "-- parse_str\n";
function ps($query) {
    parse_str($query, $r);
    echo json_encode($query), " => ", json_encode($r), "\n";
}
ps("a=1&b[]=2&b[]=3&c[x][y]=4&d[=5&e]=6&f.g=7&h g=8& i=9&j[k=10&l[m]n=11&o[ p]=12&p[]q=13");
ps("a=1&a=2&b[0]=x&b[]=y&1=one&01=zero1&-1=neg&x[1]=a&x[01]=b&x[-0]=c&x[-5]=d&x[]=e");
ps("");
ps("&&&=&a&=b&c=");
ps("a%5Bb%5D=1&%20x=2&y%00z=3&v=a%00b&w=%41%42");
ps("a=1;b=2");
ps("arr[a][b][c][d]=1&arr[a][]=2&arr[a][b][e]=3");
ps("s=1&s[]=2&t[]=1&t=2");
ps("q=a+b%2Bc&w=%zz%4&e=%");
ps("a[b][c=1&x[ ]=2&y[ ] =3&z[[a]]=4&m[a]]=5&n[a][b=6");
ps("a b.c[d e.f]=1&.x=2&[y]=3&_=4");
ps("a[9223372036854775807]=1&a[]=2&b[]=3&b[9223372036854775807]=4&b[]=5");
ps("a[9223372036854775808]=1&a[-9223372036854775808]=2&a[-9223372036854775809]=3&a[]=4");
ps("k[]=1&k[2]=2&k[]=3&k[x]=4&k[]=5");
ps("x=1&x[y]=2&x[y][z]=3&x[y]=4");
ps("a=" . urlencode("é & ü"));
ps("first\0ignored=1");
ps("this=1&GLOBALS=2&_GET=3");
ps("a[]=1&a[][]=2&a[][x]=3");
parse_str("d" . str_repeat("[a]", 64) . "=1&e=2", $r);
echo strlen(json_encode($r)), " ", isset($r['d']) ? "kept" : "dropped", " ", $r['e'], "\n";
parse_str("e=1&d" . str_repeat("[a]", 65) . "=1&f=2", $r);
echo json_encode($r), "\n";
parse_str("d=0&d" . str_repeat("[a]", 65) . "=1&f=2", $r);
echo json_encode($r), "\n";
parse_str(implode('&', array_map(fn($i) => "v$i=$i", range(1, 1002))), $r);
echo count($r), " ", $r['v1000'], " ", isset($r['v1001']) ? "set" : "unset", "\n";
parse_str(str_repeat('&', 5) . implode('&', array_map(fn($i) => "w[]=$i", range(1, 1000))), $r);
echo count($r['w']), "\n";
$prior = "old";
parse_str("n=1", $prior);
var_dump($prior);
attempt(function () { parse_str("a=1"); });
attempt(function () { parse_str([], $x); });
parse_str(12, $r);
var_dump($r);

echo "-- http_build_query\n";
echo http_build_query(['a' => 1, 'b' => [1, 2, 'x' => [3]], 5 => 'five', 'c d' => 'e f', 'n' => null, 't' => true, 'f' => false]), "\n";
echo http_build_query(['a' => 1, 7 => 2, 'b' => [8 => 9], 9 => [10 => [11 => 12]]], 'p_'), "\n";
echo http_build_query(['a' => 1, 'b' => 2], '', ';'), "\n";
echo http_build_query(['a' => 1, 'b' => [2, 3]], '', '&amp;'), "\n";
echo http_build_query(['a' => 1, 'b' => 2], '', ''), "\n";
echo http_build_query(['a b' => 'c~d e+f/g'], '', null, PHP_QUERY_RFC3986), "\n";
echo http_build_query(['a b' => 'c~d e+f/g'], '', null, PHP_QUERY_RFC1738), "\n";
echo http_build_query(['a b' => 'c~d e'], '', null, 7), "\n";
echo json_encode(http_build_query([])), json_encode(http_build_query(['x' => null])), json_encode(http_build_query(['x' => []])), "\n";
echo http_build_query(['f' => 1.5, 'g' => -0.25, 'h' => 1e100, 'i' => 0.1, 'j' => 1e15, 'k' => -0.0, 'l' => 100.0, 'm' => 0.1 + 0.2]), "\n";
echo http_build_query(['e' => INF, 'f' => -INF, 'g' => 1e-10, 'h' => 123456789012345678.0]), "\n";
echo http_build_query(['k' => [-3 => 'neg', 'é' => 'ü']], 'z'), "\n";
echo http_build_query([1, 2], '0'), "\n";
echo http_build_query(['a' => ['b' => ['c' => ['d' => 1]]]]), "\n";
echo http_build_query(['a' => 1], 5, 6), "\n";
echo http_build_query([0 => [0 => 'x']], 'n', '|', PHP_QUERY_RFC3986), "\n";
echo http_build_query(["a\0b" => "c\0d", 'key' => "\x80\xff"]), "\n";
class P {
    public $pub = 1;
    protected $pro = 2;
    private $pri = 3;
    public $arr = ['k' => 'v'];
    public $nul = null;
    public $obj;
    function __construct() { $this->obj = new stdClass(); }
    function inside() { return http_build_query($this); }
    function insideOther($other) { return http_build_query(['o' => $other]); }
}
echo http_build_query(new P()), "\n";
echo (new P())->inside(), "\n";
echo (new P())->insideOther(new P()), "\n";
$o = new stdClass();
$o->{'0'} = 'zero';
$o->{'1x'} = 'y';
$o->sub = new P();
$o->list = [1, [2]];
echo http_build_query($o, 'n_'), "\n";
echo http_build_query([new P(), [1]], 'n_'), "\n";
$o->self = $o;
echo http_build_query($o), "\n";
$o->self = null;
$e = new stdClass();
echo json_encode(http_build_query($e)), "\n";
echo http_build_query(['c' => function () { return 1; }, 'd' => 1]), "\n";
echo json_encode(http_build_query(function () { return 1; })), "\n";
attempt(fn() => http_build_query('str'));
attempt(fn() => http_build_query(1));
attempt(fn() => http_build_query(['a' => 1], []));
attempt(fn() => http_build_query(['a' => 1], '', []));
attempt(fn() => http_build_query(['a' => 1], '', null, 'x'));
echo http_build_query(['a' => 1, 'b' => 2], null, '-'), "\n";

echo "-- url(en|de)code\n";
$all = '';
for ($i = 0; $i < 256; $i++) {
    $all .= chr($i);
}
echo urlencode($all), "\n", rawurlencode($all), "\n";
var_dump(urldecode(urlencode($all)) === $all, rawurldecode(rawurlencode($all)) === $all);
foreach (['a+b', 'a%20b', '%', '%2', '%zz', '%2g', '%41%4a%4A', 'é', '+%2B+', "%00", '%%41'] as $s) {
    echo json_encode($s), ": ", json_encode(urldecode($s)), " ", json_encode(rawurldecode($s)), "\n";
}
echo urlencode(12.5), " ", rawurlencode(true), " ", urldecode(7), "\n";
echo "done\n";
