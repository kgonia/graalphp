<?php
// ext/random's default engine: seeded Mt19937 sequences in both modes, mt_rand()/rand() ranges (32- and 64-bit
// paths, rejection, legacy scaling), the CSPRNG functions' types and errors, and lcg_value()'s deprecation.

function line(...$values) { echo implode(' ', $values), "\n"; }

echo "-- seeded sequences\n";
mt_srand(42);
line(mt_rand(), mt_rand(), mt_rand(), mt_rand(), mt_rand());
mt_srand(42);
line(mt_rand(), mt_rand(1, 100), mt_rand(PHP_INT_MIN, PHP_INT_MAX), mt_rand(0, 0xFFFFFFFF), mt_rand(-5, 5));
mt_srand(0);
line(mt_rand(), mt_rand(0, 1), mt_rand(0, 255), mt_rand(0, 1023), mt_rand(1, 6));
mt_srand(-1);
line(mt_rand(), mt_rand(-1000, -1), mt_rand(PHP_INT_MIN, 0), mt_rand(0, PHP_INT_MAX));
mt_srand(0x1_0000_002A); // the seed's low 32 bits: 42
line(mt_rand(), mt_rand());
mt_srand(PHP_INT_MAX);
line(mt_rand(), mt_rand(0x7FFFFFFF, 0xFFFFFFFF), mt_rand(0x100000000, 0x1FFFFFFFF), mt_rand(-0x100000000, 0x100000000));
mt_srand(PHP_INT_MIN);
line(mt_rand(), mt_rand(3, 3), mt_rand(PHP_INT_MAX, PHP_INT_MAX), mt_rand(PHP_INT_MIN, PHP_INT_MIN));
mt_srand(42, 5); // an unknown mode is MT19937
line(mt_rand(), mt_rand());
mt_srand(42, MT_RAND_MT19937);
line(mt_rand(), mt_rand());
mt_srand(null);
var_dump(mt_srand(7));

echo "-- MT_RAND_PHP (1)\n";
mt_srand(42, 1);
line(mt_rand(), mt_rand(1, 100), mt_rand(0, PHP_INT_MAX), mt_rand(PHP_INT_MIN, PHP_INT_MAX), mt_rand(-10, 10));
mt_srand(7, 1);
line(rand(PHP_INT_MAX, PHP_INT_MIN), rand(-10, 10), rand(10, -10), rand());

echo "-- past one reload of the state (624 words)\n";
foreach ([1, 3] as $seed) {
    foreach ([0, 1] as $mode) {
        mt_srand($seed, $mode);
        $sum = 0;
        $last = 0;
        for ($i = 0; $i < 2000; $i++) {
            $last = mt_rand();
            $sum += $last % 1000;
        }
        line($seed, $mode, $sum, $last, mt_rand(1, 1000000), mt_rand(-PHP_INT_MAX, PHP_INT_MAX));
    }
}

echo "-- rand and srand\n";
srand(42);
line(rand(), rand(10, 1), rand(1, 10), rand(-3, -7), rand(0, 0));
srand(42);
line(mt_rand(), mt_rand());
srand(5, 1);
line(rand(), rand(1, 6), rand(6, 1));
mt_srand(11);
$rolls = [];
for ($i = 0; $i < 20; $i++) $rolls[] = rand(1, 6);
echo implode(' ', $rolls), "\n";
line(getrandmax(), mt_getrandmax());

echo "-- errors\n";
try { mt_rand(1); } catch (ArgumentCountError $e) { line('ArgumentCountError:', $e->getMessage()); }
try { rand(5); } catch (ArgumentCountError $e) { line('ArgumentCountError:', $e->getMessage()); }
try { mt_rand(1, 2, 3); } catch (ArgumentCountError $e) { line('ArgumentCountError:', $e->getMessage()); }
try { mt_rand(5, 1); } catch (ValueError $e) { line('ValueError:', $e->getMessage()); }
try { mt_srand("abc"); } catch (TypeError $e) { line('TypeError:', $e->getMessage()); }
try { mt_srand(1, "x"); } catch (TypeError $e) { line('TypeError:', $e->getMessage()); }
try { mt_rand("a", 5); } catch (TypeError $e) { line('TypeError:', $e->getMessage()); }
try { mt_getrandmax(1); } catch (ArgumentCountError $e) { line('ArgumentCountError:', $e->getMessage()); }
mt_srand(1.5);
line(mt_rand());
mt_srand("12");
line(mt_rand(), mt_rand("1", "9"));

echo "-- random_int and random_bytes\n";
try { random_int(5, 1); } catch (ValueError $e) { line('ValueError:', $e->getMessage()); }
try { random_bytes(0); } catch (ValueError $e) { line('ValueError:', $e->getMessage()); }
try { random_bytes(-3); } catch (ValueError $e) { line('ValueError:', $e->getMessage()); }
try { random_int(1); } catch (ArgumentCountError $e) { line('ArgumentCountError:', $e->getMessage()); }
try { random_bytes("x"); } catch (TypeError $e) { line('TypeError:', $e->getMessage()); }
var_dump(random_int(3, 3), random_int(PHP_INT_MIN, PHP_INT_MIN), random_int(PHP_INT_MAX, PHP_INT_MAX));
$ok = true;
for ($i = 0; $i < 200; $i++) {
    $r = random_int(-5, 5);
    $ok = $ok && is_int($r) && $r >= -5 && $r <= 5;
    $w = random_int(PHP_INT_MIN, PHP_INT_MAX);
    $ok = $ok && is_int($w);
    $p = random_int(0, 1023);
    $ok = $ok && $p >= 0 && $p <= 1023;
}
var_dump($ok);
var_dump(strlen(random_bytes(1)), strlen(random_bytes(7)), strlen(random_bytes(4096)), is_string(random_bytes(3)));

echo "-- lcg_value\n";
$x = lcg_value();
var_dump(is_float($x), $x > 0 && $x < 1);

echo "-- the extension\n";
var_dump(extension_loaded('random'), extension_loaded('Random'), function_exists('mt_srand'));
