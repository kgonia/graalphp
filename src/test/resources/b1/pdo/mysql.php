<?php
$d = new PDO('mysql:host=127.0.0.1;port=3306;dbname=pdo;charset=utf8mb4', 'root', '', [
    PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
    PDO::ATTR_EMULATE_PREPARES => false,
]);
$d->exec('CREATE TEMPORARY TABLE w4 (id INTEGER AUTO_INCREMENT PRIMARY KEY, label VARCHAR(100) UNIQUE, bin VARBINARY(32), f FLOAT, y YEAR, b BIT(3))');
var_dump(pdo_drivers() === PDO::getAvailableDrivers(), extension_loaded('pdo_mysql'));
var_dump($d->getAttribute(PDO::ATTR_CONNECTION_STATUS));
var_dump($d->getAttribute(PDO::ATTR_EMULATE_PREPARES));
var_dump(str_contains($d->getAttribute(PDO::ATTR_SERVER_INFO), 'Uptime:'));
$raw = "\x00\xff\xfe\x80abc\xc3\x28";
$s = $d->prepare('INSERT INTO w4(label, bin, f, y, b) VALUES (:val, :bin, :f, :y, :b)');
$s->bindValue(':val', 'naïve');
$s->bindValue(':bin', $raw);
$s->bindValue(':f', 0.1);
$s->bindValue(':y', 2026, PDO::PARAM_INT);
$s->bindValue(':b', 5, PDO::PARAM_INT);
$s->execute();
var_dump($d->lastInsertId(), $s->rowCount(), $d->getAttribute(PDO::ATTR_DRIVER_NAME));

// P0-2: inTransaction() remains false after failed statements (dup key, syntax, unknown col), beginTransaction() succeeds
try { $d->exec("INSERT INTO w4(label) VALUES ('naïve')"); } catch (PDOException $e) {}
var_dump($d->inTransaction());
try { $d->query('SELEC 1'); } catch (PDOException $e) {}
var_dump($d->inTransaction());
try { $d->query('SELECT missing_col FROM w4'); } catch (PDOException $e) {}
var_dump($d->inTransaction());

$d->beginTransaction();
var_dump($d->inTransaction());
$s->bindValue(':val', 'temporary');
$s->execute();
$d->rollBack();

$q = $d->query('SELECT id, label, bin, f, y, b FROM w4');
var_dump($q->getColumnMeta(0), $q->getColumnMeta(1));
$row = $q->fetch(PDO::FETCH_ASSOC);
echo 'bin_hex=', bin2hex($row['bin']), ' same=', ($row['bin'] === $raw ? '1' : '0'), "\n";
unset($row['bin']);
var_dump($q->rowCount(), $row, $q->fetch(), $d->inTransaction());

// Emulated mode: P0-1, P0-2, P1-1
$d->setAttribute(PDO::ATTR_EMULATE_PREPARES, true);
$ins2 = $d->prepare('INSERT INTO w4(label, bin, f, y, b) VALUES (?, ?, ?, ?, ?)');
$ins2->bindValue(1, 'emu');
$ins2->bindValue(2, $raw);
$ins2->bindValue(3, 0.1);
$ins2->bindValue(4, 2026, PDO::PARAM_INT);
$ins2->bindValue(5, 5, PDO::PARAM_INT);
$ins2->execute();
$emuId = (int) $d->lastInsertId();
try { $d->query('SELEC 1'); } catch (PDOException $e) {}
var_dump($d->inTransaction());
$d->beginTransaction();
var_dump($d->inTransaction());
$d->rollBack();
$q = $d->prepare('SELECT label, bin, f, y, b FROM w4 WHERE id = ?');
$q->execute([$emuId]);
$erow = $q->fetch(PDO::FETCH_ASSOC);
echo 'emu_bin_hex=', bin2hex($erow['bin']), "\n";
unset($erow['bin']);
var_dump($erow, $d->quote("a'b"));
$d->exec("SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'");
var_dump($d->quote("a'b"));

// P1-3: MySQL connection error codes & format (1045, 1049, 2002)
foreach ([
    ['mysql:host=127.0.0.1;port=3306;dbname=pdo', 'root', 'wrong_pass'],
    ['mysql:host=127.0.0.1;port=3306;dbname=nonexistent_pdo_db', 'root', ''],
    ['mysql:host=127.0.0.1;port=1;dbname=pdo', 'root', ''],
] as [$cdsn, $cuser, $cpass]) {
    try {
        new PDO($cdsn, $cuser, $cpass);
    } catch (PDOException $e) {
        $msg = preg_replace("/@'[^']+'/", "@'host'", $e->getMessage());
        $info = $e->errorInfo;
        $info[2] = preg_replace("/@'[^']+'/", "@'host'", $info[2]);
        var_dump($e->getCode(), $msg, $info);
    }
}
