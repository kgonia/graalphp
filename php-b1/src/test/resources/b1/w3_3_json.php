<?php
// W3-3: ext/json through the shared core (JsonCore), the same on Truffle PHP and B1.
function show($label, $value) {
    echo $label, ': ', var_export($value, true), "\n";
}

class Point implements JsonSerializable {
    public $x = 1;
    protected $hidden = 2;
    private $secret = 3;
    public $y;
    public function __construct($y = 4) { $this->y = $y; }
    #[\ReturnTypeWillChange]
    public function jsonSerialize() { return ['x' => $this->x, 'y' => $this->y]; }
}
class Plain {
    public $a = 1;
    public $b = [1, 2];
    protected $c = 3;
}
class Self_ implements JsonSerializable {
    public $v = 'me';
    #[\ReturnTypeWillChange]
    public function jsonSerialize() { return $this; }
}

echo json_encode([1, 2, 3]), "\n";
echo json_encode(['a' => 1, 'b' => [true, false, null], 'c' => 1.5, 'd' => 0.1 + 0.2]), "\n";
echo json_encode([3 => 'x', 4 => 'y']), "\n";
echo json_encode([]), ' ', json_encode([], JSON_FORCE_OBJECT), "\n";
echo json_encode("a/b \"q\" <tag> & 'apos' \t\n é ☃ 😀"), "\n";
echo json_encode("a/b <tag> & 'apos' \"q\"", JSON_UNESCAPED_SLASHES | JSON_HEX_TAG | JSON_HEX_AMP | JSON_HEX_APOS | JSON_HEX_QUOT), "\n";
echo json_encode("é ☃ 😀 \u{2028}", JSON_UNESCAPED_UNICODE), "\n";
echo json_encode("\u{2028}", JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_LINE_TERMINATORS), "\n";
echo json_encode(['n' => '12', 'f' => '1.50', 's' => 'x12'], JSON_NUMERIC_CHECK), "\n";
echo json_encode(10.0), ' ', json_encode(10.0, JSON_PRESERVE_ZERO_FRACTION), ' ', json_encode(-0.0), ' ', json_encode(1e100), "\n";
echo json_encode(['a' => [1, ['b' => 2]], 'e' => [], 'o' => new stdClass()], JSON_PRETTY_PRINT), "\n";
echo json_encode(new Point()), "\n";
echo json_encode(new Plain()), "\n";
echo json_encode(new Self_()), "\n";
echo json_encode([new Point(7), 'k' => new Plain()]), "\n";
$o = new stdClass();
$o->name = 'n';
$o->list = [1, 2];
$o->{'1'} = 'one';
echo json_encode($o), "\n";
echo json_encode(function () {}), "\n";

show('bad-utf8', json_encode("a\xffb"));
show('error', json_last_error());
show('msg', json_last_error_msg());
show('ignore', json_encode("a\xffb", JSON_INVALID_UTF8_IGNORE));
show('substitute', json_encode("a\xffb", JSON_INVALID_UTF8_SUBSTITUTE));
show('partial', json_encode(['ok', "a\xffb"], JSON_PARTIAL_OUTPUT_ON_ERROR));
show('error', json_last_error());
show('nan', json_encode(NAN));
show('msg', json_last_error_msg());
$deep = [[[[1]]]];
show('depth', json_encode($deep, 0, 2));
show('msg', json_last_error_msg());
$r = new stdClass();
$r->self = $r;
show('recursion', json_encode($r));
$r->self = null;
show('msg', json_last_error_msg());
try {
    json_encode(NAN, JSON_THROW_ON_ERROR);
} catch (JsonException $e) {
    show('JsonException', [$e->getMessage(), $e->getCode(), $e instanceof Exception]);
}
show('after-throw', json_last_error());

show('decode', json_decode('{"a":1,"b":[1,2,{"c":null}],"d":1.5,"e":"xé😀\n"}', true));
show('decode-obj', json_decode('{"a":{"b":[]},"":1}'));
show('decode-list', json_decode('[1, "2", true, false, null, -0, 1e2, 12345678901234567890]'));
show('bigint', json_decode('[12345678901234567890]', true, 512, JSON_BIGINT_AS_STRING));
show('int-edge', json_decode('[9223372036854775807, -9223372036854775808, 9223372036854775808]'));
show('flags-assoc', json_decode('{"a":{"b":1}}', null, 512, JSON_OBJECT_AS_ARRAY));
show('assoc-false', json_decode('{"a":1}', false, 512, JSON_OBJECT_AS_ARRAY));
show('scalar', json_decode('"str"'));
show('empty', json_decode(''));
show('error', json_last_error());
show('syntax', json_decode('{"a":1,}'));
show('msg', json_last_error_msg());
show('mismatch', json_decode('[1}'));
show('msg', json_last_error_msg());
show('ctrl', json_decode("\"a\x01\""));
show('msg', json_last_error_msg());
show('utf16', json_decode('"\ud800"'));
show('msg', json_last_error_msg());
show('nul-prop', json_decode('{"\u0000a":1}'));
show('msg', json_last_error_msg());
show('depth', json_decode('[[1]]', true, 1));
show('msg', json_last_error_msg());
show('ok', json_decode('[[1]]', true, 3));
show('error', json_last_error());
show('invalid-ignore', json_decode("\"a\xffb\"", false, 512, JSON_INVALID_UTF8_IGNORE));
show('invalid-sub', bin2hex(json_decode("\"a\xffb\"", false, 512, JSON_INVALID_UTF8_SUBSTITUTE)));
try {
    json_decode('{', false, 512, JSON_THROW_ON_ERROR);
} catch (JsonException $e) {
    show('JsonException', [$e->getMessage(), $e->getCode()]);
}
try {
    json_decode('[]', false, 0);
} catch (ValueError $e) {
    show('ValueError', $e->getMessage());
}
show('roundtrip', json_decode(json_encode(['k' => ['v' => [1.25, 'é']]]), true));
show('constants', [JSON_HEX_TAG, JSON_PRETTY_PRINT, JSON_THROW_ON_ERROR, JSON_ERROR_SYNTAX, JSON_ERROR_NONE,
    JSON_OBJECT_AS_ARRAY, JSON_BIGINT_AS_STRING, JSON_INVALID_UTF8_SUBSTITUTE, JSON_ERROR_NON_BACKED_ENUM]);
