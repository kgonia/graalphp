<?php
// http_build_query() of an enum case (Truffle PHP; B1 has no enums): php_url_encode_scalar encodes a backed case's
// value; a pure enum's case is a ValueError, and php-src encodes on regardless, each further one's ValueError
// taking the earlier as its previous, each placed at the call (its file and line, caught or uncaught). The enum
// given as the data itself is a TypeError.
enum Suit: string { case Hearts = 'H'; case Spaced = 'x y'; }
enum Num: int { case One = 1; case Minus = -7; }
enum Plain { case A; case B; }
function show($e) {
    while ($e) {
        echo get_class($e), ": ", $e->getMessage(), " @ ", $e->getFile() === __FILE__ ? 'this file' : $e->getFile(), ":", $e->getLine(), "\n";
        $e = $e->getPrevious();
    }
    echo "--\n";
}
echo http_build_query(['s' => Suit::Hearts, 'n' => 1]), "\n";
echo http_build_query(['s' => [Suit::Hearts, Num::One], 'o' => (object) ['e' => Num::Minus]]), "\n";
echo http_build_query(['s' => Num::One], 'p_'), "\n";
echo http_build_query([Suit::Hearts, Num::One], 'p_'), "\n";
echo http_build_query(['s' => Suit::Spaced, 3 => Suit::Spaced], 'n'), "\n";
echo http_build_query(['s' => Suit::Spaced], '', '&', PHP_QUERY_RFC3986), "\n";
try { echo http_build_query(['s' => Plain::A]), "\n"; } catch (Throwable $e) { show($e); }
try { echo http_build_query(['x' => 1, 's' => [Plain::A]]), "\n"; } catch (Throwable $e) { show($e); }
try { echo http_build_query(['a' => Plain::A, 'b' => Plain::B, 'c' => [Plain::A]]), "\n"; } catch (Throwable $e) { show($e); }
try { echo http_build_query(['a' => Plain::A, 's' => Suit::Hearts]), "\n"; } catch (Throwable $e) { show($e); }
$o = new stdClass;
$o->e = Suit::Hearts;
$o->p = Plain::A;
try { echo http_build_query($o), "\n"; } catch (Throwable $e) { show($e); }
try { echo http_build_query(Suit::Hearts), "\n"; } catch (Throwable $e) { show($e); }
try { echo http_build_query(Plain::A), "\n"; } catch (Throwable $e) { show($e); }
echo "-- uncaught\n";
http_build_query(['a' => Plain::A, 'b' => Plain::B]);
echo "not reached\n";
