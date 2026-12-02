<?php
// strip_tags(): php_strip_tags_ex's state machine (tags, quotes, comments, PHP and XML processing instructions,
// DOCTYPE), php_tag_find's normalization of allowed tags, the allowed tags as a string or an array, and its
// parameters' types, objects among them converted by __toString.
function attempt($f) {
    try {
        try {
            try {
                return $f();
            } catch (ArgumentCountError $e) { echo "ArgumentCountError: ", $e->getMessage(), "\n"; }
        } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
    } catch (Error $e) { echo "Error: ", $e->getMessage(), "\n"; }
    return null;
}

$cases = [
    ['<a href="x">link</a> <b>bold</b>', null],
    ['<a href="x">link</a> <b>bold</b>', '<b>'],
    ['<a href="x">link</a> <b>bold</b>', ['b', 'A']],
    ['<a/b>x</a/b><br/> <br /> <a / >', '<a/b><br>'],
    ['<a/ >q', '<a/>'],
    ['<>empty<>', '<>'],
    ['x < y and y > z', null],
    ['<p>a<!-- comment <b> -->b</p>', '<p>'],
    ['<?php echo "x"; ?>after', null],
    ['<?xml version="1.0"?><r>t</r>', '<r>'],
    ['<!DOCTYPE html><html>t</html>', null],
    ['<!doctype html><p>t</p>', '<p>'],
    ['<a title="x>y">t</a>', '<a>'],
    ["<a title='x>y'>t</a>", null],
    ['<<b>>nested<</b>>', null],
    ['<b <i>>x', '<b>'],
    ["a\0b<b>\0c</b>", '<b>'],
    ['<a\'b>quote<c">', null],
    ['"<b>"', null],
    ['<?= (1)?>x<?("x")?>y', null],
    ['<?php if ($a > 1) { echo ")"; } ?>z', null],
    ['<!--x-->y<!-x>z', null],
    ['<!-- a -- b -->c', null],
    ['<script>alert(1)</script>text', '<script>'],
    ['<B>Upper</B><b>lower</b>', '<B>'],
    ['<b>x', ''],
    ['< b>x', null],
    ["<\tb>x", null],
    ["<b>x<\n/b>", '<b>'],
    ['<br>a<br/>b<BR>c', 'br'],
    ['<?xml?>tail', null],
    ['<!doctypeE x>', null],
    ['<a href=\'"\'>q</a>', '<a>'],
    ['<p class="x\\"y">t</p>', '<p>'],
    ["<p>\x80\xff<\xc3\xa9>é</p>", '<p>'],
    ['text <with> <unclosed', null],
    ['<?php "unterminated', null],
    ['<!-- unterminated', null],
    ['<?xml version="1.0"?><a>-></a>', '<a>'],
    ['<p>a</p><P>b</P>', ['p']],
    ['<ul><li>x</li></ul>', '<ul><li>'],
    ['<a>x</a>', '<ab>'],
    ['<ab>x</ab>', '<a>'],
    ["<a\0b>x</a>", '<ab>'],
];
foreach ($cases as $case) {
    echo json_encode(strip_tags($case[0], $case[1])), "\n";
}
echo json_encode(strip_tags('<a>x</a>', [])), "\n";
echo json_encode(strip_tags('<a>x</a><b>y</b>', [1 => 'a', 'k' => 'b'])), "\n";
echo json_encode(strip_tags('<1>x</1>', 1)), "\n";
echo json_encode(strip_tags('<a>x</a>', ['<a>'])), "\n";
echo json_encode(strip_tags('<1.5>x</1.5>', 1.5)), "\n";
echo json_encode(strip_tags('<1>x</1>', true)), "\n";
echo json_encode(strip_tags(123)), "\n";
echo json_encode(strip_tags(1.25)), "\n";
echo json_encode(strip_tags(false)), "\n";
echo json_encode(strip_tags('<a>q</a>', [null, true, 1.5])), "\n";
echo json_encode(strip_tags('<a>q</a><b>r</b>', ['a', ['nested']])), "\n";
echo json_encode(strip_tags('<1>q</1>', [1, 2])), "\n";
echo json_encode(attempt(fn() => strip_tags('<b>x</b>', new stdClass))), "\n";
echo json_encode(attempt(fn() => strip_tags([]))), "\n";
echo json_encode(attempt(fn() => strip_tags('<a>', [new stdClass]))), "\n";
echo json_encode(attempt(fn() => strip_tags())), "\n";
echo json_encode(strip_tags(null)), "\n";
echo json_encode(strip_tags('<b>t</b>', null)), "\n";

class T {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __toString(): string { echo "[ts {$this->n}]"; return $this->n; }
}
echo json_encode(strip_tags(new T('<b>x</b><i>y</i>'), [new T('i')])), "\n";
echo json_encode(strip_tags('<b>x</b>', new T('<b>'))), "\n";
echo "done\n";
