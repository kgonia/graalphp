<?php

enum Suit {
    case Hearts;
    case Spades;
}

enum Code: int {
    case Ok = 200;
    case Missing = 404;
}

enum Status: string {
    case Active = 'active';
}

// var_dump formatting (direct, in array, via ref)
var_dump(Suit::Hearts);
var_dump(Code::Ok);
$arr = [Suit::Hearts, Code::Missing];
$ref = &$arr[0];
var_dump($arr);
unset($ref);

// serialize / unserialize roundtrip and errors
$s1 = serialize(Suit::Hearts);
$s2 = serialize(Code::Ok);
echo $s1 . "\n" . $s2 . "\n";
var_dump(unserialize($s1) === Suit::Hearts);
var_dump(unserialize($s2) === Code::Ok);
var_dump(@unserialize('E:12:"Suit:Missing";'));
var_dump(@unserialize('E:14:"stdClass:Hello";'));

// json_encode
var_dump(json_encode(Code::Ok), json_encode(Status::Active), json_encode(Suit::Hearts));

// ValueError / TypeError / ArgumentCountError on from & tryFrom
foreach ([
    fn() => Code::from(999),
    fn() => Status::from('missing'),
    fn() => Status::from(123),
    fn() => Code::from([]),
    fn() => Status::from([]),
    fn() => Code::from(),
    fn() => Code::tryFrom(),
] as $i => $fn) {
    try {
        $fn();
        echo "case $i: ok\n";
    } catch (Throwable $e) {
        echo "case $i: " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

// Forbidden runtime ops: new, clone, dynamic prop, readonly prop write
foreach ([
    fn() => new Suit(),
    fn() => clone Suit::Hearts,
    fn() => (function () { $x = Suit::Hearts; $x->extra = 1; })(),
    fn() => (function () { $x = Suit::Hearts; $x->name = 'Other'; })(),
    fn() => (function () { $x = Code::Ok; $x->value = 201; })(),
] as $i => $fn) {
    try {
        $fn();
        echo "forbid $i: ok\n";
    } catch (Throwable $e) {
        echo "forbid $i: " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

// Duplicate backing value (lazy check: cases() works, access/from/tryFrom throws Error)
enum Dup: int {
    case A = 1;
    case B = 1;
}
echo "dup cases: " . count(Dup::cases()) . "\n";
foreach ([
    fn() => Dup::A,
    fn() => Dup::from(1),
    fn() => Dup::tryFrom(1),
] as $i => $fn) {
    try {
        $fn();
    } catch (Throwable $e) {
        echo "dup $i: " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

// Wrong backing type on enum case
enum BadVal: int {
    case A = 'not-an-int';
}
try {
    var_dump(BadVal::A);
} catch (Throwable $e) {
    echo "badval: " . get_class($e) . ": " . $e->getMessage() . "\n";
}

// Statement-bound enum cannot be referenced before its declaration statement
try {
    var_dump(LateEnum::First);
} catch (Throwable $e) {
    echo "late: " . get_class($e) . ": " . $e->getMessage() . "\n";
}
enum LateEnum {
    case First;
}
var_dump(LateEnum::First->name);
