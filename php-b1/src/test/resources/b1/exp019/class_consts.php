<?php
class A {
    const PUB = 'a';
    protected const PROT = 'p';
    private const PRIV = 'v';
    #[\Deprecated("since now")]
    const DEP = 'd';
    const ARR = [1, 2, ['k' => 'v']];
    const REF = self::PUB . B::LATE;
    public static function readPriv() { return self::PRIV . A::PRIV; }
    public static function readProt() { return A::PROT; }
}
class B extends A {
    const LATE = '+b';
    public static function readProt() { return A::PROT . B::PROT; }
}
interface I { const X = 'ix'; }
class CI implements I {}
enum Suit: string {
    case Hearts = 'H';
    case Spades = 'S';
    const Wild = self::Spades;
    #[\Deprecated]
    case Old = 'O';
}
enum Plain { case One; case Two; }
class T { const float Y = 1; const int|string Z = 'z'; }
class L { const V = LATE_G . '!'; }
class P { const N = 'P'; public static function n() { return static::N . self::N . P::N; } }
class Q extends P { const N = 'Q'; }

function reads() {
    return [A::PUB, A::ARR[2]['k'], B::PUB, A::REF, CI::X, I::X, Suit::Hearts->value, Suit::Wild->name, Plain::Two->name,
        T::Y, T::Z, B::LATE];
}
for ($i = 0; $i < 3; $i++) echo json_encode(reads()), "\n";
var_dump(T::Y);
var_dump(Suit::Hearts === Suit::from('H'), Suit::Wild === Suit::Spades, Plain::One === Plain::One);
for ($i = 0; $i < 3; $i++) {
    try { echo A::PROT; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { echo A::PRIV; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { echo A::NOPE; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    echo B::readProt(), A::readPriv(), A::readProt(), "\n";
}
function dep() { return A::DEP . Suit::Old->value; }
echo dep(), dep(), "\n";
function rfc() { return DateTimeInterface::RFC7231; }
echo rfc(), "\n", rfc(), "\n";
function lateRead() { return L::V; }
try { echo lateRead(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
define('LATE_G', 'x');
echo lateRead(), lateRead(), "\n";
echo P::n(), Q::n(), "\n";
$arr = A::ARR; $arr[] = 3; echo json_encode(A::ARR), json_encode($arr), "\n";
try { echo NoSuchClass::X; } catch (Error $e) { echo $e->getMessage(), "\n"; }
spl_autoload_register(function ($c) { echo "autoload($c)\n"; if ($c === 'Auto') { eval('class Auto { const K = "auto"; }'); } });
function auto() { return Auto::K; }
echo auto(), auto(), "\n";
