<?php
// password_hash() and its family as ext/standard/password.c with libargon2 (bcrypt "2y", argon2i, argon2id:
// algorithms by name and number, options, ValueErrors and the ignored salt), password_verify() of every crypt()
// scheme and of argon2 hashes made by PHP 8.5.13, and crypt() with fixed salts of each scheme (the "*0" and "*1"
// failures). Salts are random: hashes are checked through password_verify() and password_get_info().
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
function shape($hash) {
    // the hash without its random salt and digest
    return $hash === null ? null : preg_replace('/\$[^$]*\$[^$]*$/', '$<salt>$<hash>', $hash) . " (" . strlen($hash) . ")";
}

echo "-- constants\n";
var_dump(PASSWORD_DEFAULT, PASSWORD_BCRYPT, PASSWORD_BCRYPT_DEFAULT_COST, PASSWORD_ARGON2I, PASSWORD_ARGON2ID,
    PASSWORD_ARGON2_DEFAULT_MEMORY_COST, PASSWORD_ARGON2_DEFAULT_TIME_COST, PASSWORD_ARGON2_DEFAULT_THREADS,
    PASSWORD_ARGON2_PROVIDER, CRYPT_SALT_LENGTH, CRYPT_BLOWFISH, CRYPT_SHA512);
var_dump(password_algos());

echo "-- bcrypt\n";
$h = password_hash("secret", PASSWORD_BCRYPT, ['cost' => 4]);
echo substr($h, 0, 7), " ", strlen($h), "\n";
var_dump(password_verify("secret", $h), password_verify("Secret", $h), password_verify("secret\0x", $h));
var_dump(password_get_info($h), password_needs_rehash($h, PASSWORD_BCRYPT, ['cost' => 4]), password_needs_rehash($h, PASSWORD_BCRYPT));
$h = password_hash("x", PASSWORD_DEFAULT, ['cost' => '5abc']);
var_dump(password_get_info($h)['options']);
$h = password_hash(str_repeat('long', 30), null, ['cost' => 4]);
var_dump(password_verify(str_repeat('long', 18), $h), password_verify(str_repeat('long', 17), $h));
foreach ([0, 1, '2y', true, 1.0, null] as $algo) {
    echo json_encode($algo), ": ", shape(attempt(function () use ($algo) { return password_hash("x", $algo, ['cost' => 4]); })), "\n";
}
attempt(fn() => password_hash("a\0b", PASSWORD_BCRYPT, ['cost' => 3]));
attempt(fn() => password_hash("ab", PASSWORD_BCRYPT, ['cost' => 3]));
attempt(fn() => password_hash("ab", PASSWORD_BCRYPT, ['cost' => 32]));
attempt(fn() => password_hash("ab", PASSWORD_BCRYPT, ['cost' => null]));
attempt(fn() => password_hash("x", 'nope'));
attempt(fn() => password_hash("x", 9));
attempt(fn() => password_hash("x", []));
attempt(fn() => password_hash("x", PASSWORD_BCRYPT, 'cost'));
echo shape(attempt(fn() => password_hash("x", PASSWORD_BCRYPT, ['cost' => 4, 'salt' => 'ignored']))), "\n";
echo shape(attempt(fn() => password_hash("x", PASSWORD_BCRYPT, ['salt' => null, 'cost' => 4]))), "\n";

echo "-- password_get_info, password_needs_rehash\n";
$b = '$2y$04$abcdefghijklmnopqrstuuRlRbSFv4xZcuAPCBRdfiMlBYFVkUvEe';
foreach ([$b, '$2y$99$' . str_repeat('a', 53), '$2y$xx$' . str_repeat('a', 53), 'X2y$04$' . str_repeat('a', 53),
          '$2y$04$short', '$argon2i$v=19$m=1024,t=2,p=2$c29tZXNhbHQ$aGFzaA', '$argon2id$m=10$', '$argon2id$v=19$m=7,t=x',
          'Xargon2i$v=19$m=1,t=2,p=3', '$argon2i$v=19$m= 12,t=-3,p=+4', '$1$abc$xyz', '', '$', '$$', '$2a$04$x'] as $hash) {
    echo json_encode($hash), " => ", json_encode(password_get_info($hash)), "\n";
}
var_dump(password_needs_rehash($b, PASSWORD_BCRYPT, ['cost' => 4]), password_needs_rehash($b, PASSWORD_BCRYPT),
    password_needs_rehash($b, 'nope'), password_needs_rehash($b, PASSWORD_ARGON2I), password_needs_rehash($b, null, ['cost' => '4']),
    password_needs_rehash('$1$abc$xyz', PASSWORD_DEFAULT));
$a = '$argon2i$v=19$m=65536,t=4,p=1$c29tZXNhbHQ$aGFzaA';
var_dump(password_needs_rehash($a, PASSWORD_ARGON2I), password_needs_rehash($a, PASSWORD_ARGON2I, ['threads' => 2]),
    password_needs_rehash($a, PASSWORD_ARGON2ID), password_needs_rehash($a, PASSWORD_ARGON2I, ['memory_cost' => 65536, 'time_cost' => 4]),
    password_needs_rehash('$argon2i$v=16$m=65536,t=4,p=1$c29tZXNhbHQ$aGFzaA', PASSWORD_ARGON2I),
    password_needs_rehash('$argon2i$v=x$m=65536,t=4,p=1$c29tZXNhbHQ$aGFzaA', PASSWORD_ARGON2I),
    password_needs_rehash('$argon2i$v=19$m=65536,t=4', PASSWORD_ARGON2I),
    password_needs_rehash('$argon2i$v=19$m=65536,t=4,p=1', PASSWORD_ARGON2I, ['memory_cost' => '65536']));
attempt(function () use ($b) { return password_needs_rehash($b, []); });

echo "-- password_verify of crypt() schemes\n";
var_dump(password_verify('rasmuslerdorf', '$2y$07$BCryptRequires22Chrcte/VlQH0piJtjXl.0t1XkA8pw9dMXTpOq'));
var_dump(password_verify('rasmuslerdorf', '$1$rasmusle$rISCgZzpwk3UhDidwXvin0'));
var_dump(password_verify('rasmuslerdorf', 'rl.3StKT.4T8M'));
var_dump(password_verify('rasmuslerdorf', '_J9..rasmBYk8r9AiWNc'));
var_dump(password_verify('rasmuslerdorf', '$5$rounds=5000$usesomesillystri$KqJWpanXZHKq2BOB43TSaYhEWsQ1Lr5QNyPCDH/Tp.6'));
var_dump(password_verify('rasmuslerdorf', '$6$rounds=5000$usesomesillystri$D4IrlXatmP7rx3P3InaxBeoomnAihCKRVQP22JZ6EY47Wc6BkroIuUUBOov1i.S5KPgErtP/EN5mcO.ChWQW21'));
var_dump(password_verify('x', ''), password_verify('x', '*0'), password_verify('', '$2y$04$'), password_verify('rasmuslerdorf', 'rl.3StKT.4T8Mextra'));

echo "-- argon2\n";
// hashes PHP 8.5.13 made (libargon2): each verifies, a wrong password doesn't
$made = [
    ['pässwörd', '$argon2i$v=19$m=8,t=1,p=1$RjJ3NUpQRU1ETkdjOUE4MQ$7D0ZnE/rC+K2zt1P9916MiBtG9Yx1YuprZ2tt9Rzruo'],
    ['pässwörd', '$argon2id$v=19$m=64,t=2,p=2$bWYvVUZKY0hwR3h4aE5hbg$vBUMvOyB3Rv10ZoDZ63WM+CDQ/5FHnMTcvDEpdHM994'],
    ['pässwörd', '$argon2i$v=19$m=1024,t=3,p=4$NktqMVpNSkpoWURCYW5ZZw$2ylDU9pnNhgl7M0Z6+hseg0ZoZE1xhuyxxpRptRRyEQ'],
    ['pässwörd', '$argon2id$v=19$m=100,t=1,p=3$OTJtVUNiMDlNLzQ1NGpKdA$cK1Q3Ox+jrialWQThDi8uP6TjCnBaYnWHcPQkcHZi/E'],
    ['', '$argon2id$v=19$m=16,t=2,p=1$dVg3U2YxOTVoOHFHb2RhdQ$Fy3u7CWeXD7+MPsieV1lSpB9Wv1wCzCgHRFx0+LnXg4'],
    ["a\0b", '$argon2i$v=19$m=520,t=2,p=1$UjUzdHN5RDBQYW5lYkl5TQ$INxXLqaHWT6kYR+mfCVxZFp/Ubkiki8EgcaXBmj97m0'],
    [str_repeat('long', 50), '$argon2id$v=19$m=4096,t=1,p=1$VkVQT0FSbXF4aTZCT3ZLYQ$gV3UBCE5TcncUds0bKNQHW/1KPW576R49AcpDNT/Y3A'],
    ['default', '$argon2id$v=19$m=65536,t=4,p=1$RVFWVDlWUzZtY3lnbU1pNQ$X/iz4SFJKFwr1g08N8Zy2XVqJ/L/sg7uu36qrTN1B6o'],
    ['default', '$argon2i$v=19$m=65536,t=4,p=1$MG5FUk9nWGguRU0yQ2tlVw$3OmgSxu2FfcUGG09ByYQdPH5Pw2RvCFFvB0Bl83aSOo'],
];
foreach ($made as $pair) {
    echo json_encode(password_get_info($pair[1])), " ";
    var_dump(password_verify($pair[0], $pair[1]), password_verify($pair[0] . "x", $pair[1]));
}
// hashes made here: the same shape, and they verify
$sets = [[PASSWORD_ARGON2I, ['memory_cost' => 8, 'time_cost' => 1, 'threads' => 1]],
         [PASSWORD_ARGON2ID, ['memory_cost' => 64, 'time_cost' => 2, 'threads' => 2]],
         [PASSWORD_ARGON2ID, ['memory_cost' => 100, 'time_cost' => 1, 'threads' => 3]],
         [2, ['memory_cost' => 16, 'time_cost' => 2]],
         [3, ['memory_cost' => 16, 'time_cost' => 1, 'threads' => '2']]];
foreach ($sets as $set) {
    $hash = password_hash("pässwörd", $set[0], $set[1]);
    echo shape($hash), " ", json_encode(password_get_info($hash)), " ";
    var_dump(password_verify("pässwörd", $hash), password_verify("passwörd", $hash), password_needs_rehash($hash, $set[0], $set[1]));
}
$hash = password_hash("default", PASSWORD_ARGON2ID);
echo shape($hash), "\n";
var_dump(password_verify("default", $hash), password_needs_rehash($hash, PASSWORD_ARGON2ID));
var_dump(strlen(password_hash("a\0b", PASSWORD_ARGON2I, ['memory_cost' => 8, 'time_cost' => 1])));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['memory_cost' => 7]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['memory_cost' => 8, 'threads' => 2]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['time_cost' => 0]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['threads' => 0]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['threads' => 16777216]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['memory_cost' => -1]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2ID, ['time_cost' => -1]));
attempt(fn() => password_hash('pw', PASSWORD_ARGON2I, ['memory_cost' => 4294967296]));
echo shape(attempt(fn() => password_hash('pw', PASSWORD_ARGON2I, ['memory_cost' => 8, 'time_cost' => 1, 'salt' => 'x']))), "\n";
foreach (['$argon2i$v=19$m=8,t=1,p=1$c2FsdHNhbHQ$', '$argon2i$v=19$m=8,t=1,p=1$c2FsdA$aGFzaGhhc2g', '$argon2i$m=8,t=1,p=1$c2FsdHNhbHQ$aGFzaGhhc2g',
          '$argon2i$v=19$m=08,t=1,p=1$c2FsdHNhbHQ$aGFzaGhhc2g', '$argon2i$v=19$m=8,t=1,p=1$c2FsdHNhbHQ$aGFzaGhhc2g$', '$argon2i$v=19$m=8,t=1,p=1$c2FsdHNhbHQ$aGFzaGhhc2h',
          '$argon2id$v=19$m=8,t=1,p=1$c2FsdHNhbHQ$aGFzaGhhc2g', '$argon2i$v=19$m=8,t=0,p=1$c2FsdHNhbHQ$aGFzaGhhc2g', '$argon2i$v=19$m=8,t=1,p=2$c2FsdHNhbHQ$aGFzaGhhc2g'] as $bad) {
    var_dump(password_verify('pw', $bad));
}

echo "-- crypt\n";
foreach (['rl', '_J9..rasm', '$1$rasmusle$', '$2y$07$usesomesillystringforsalt$', '$5$rounds=5000$usesomesillystringforsalt$',
          '$6$rounds=5000$usesomesillystringforsalt$', '$5$saltstring', '$6$saltstring', '$5$rounds=1000$x', '$6$rounds=1001$x$', '$5$rounds=999$x$', '$6$rounds=01000$x$', '$5$rounds=1000x$y',
          '*0', '*1', '*2', '!!', '', 'a', '$2y$04$tooshort', '$2y$03$abcdefghijklmnopqrstuu', '$2a$04$abcdefghijklmnopqrstuu',
          '$2x$04$abcdefghijklmnopqrstuu', '$2b$04$abcdefghijklmnopqrstuu', '$2$04$abcdefghijklmnopqrstuu', '$3$', "a\0",
          '_J9..', '_J9..rasmXX', '$5$rounds=10$saltstring', '$6$rounds=999999999999$saltstring', '$5$' . str_repeat('s', 200),
          '$1$' . str_repeat('s', 20), '$1$', '$1$$', 'ab' . str_repeat('c', 200)] as $salt) {
    echo json_encode($salt), " => ", json_encode(crypt('rasmuslerdorf', $salt)), "\n";
}
echo json_encode(crypt("a\0b", 'ab')), " ", json_encode(crypt('', 'ab')), " ", json_encode(crypt(str_repeat('k', 100), '$1$x$')), "\n";
attempt(fn() => crypt('x'));
attempt(fn() => crypt([], 'ab'));
echo "done\n";
