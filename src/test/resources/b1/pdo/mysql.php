<?php
$d = new PDO('mysql:host=127.0.0.1;port=3306;dbname=pdo;charset=utf8mb4', 'root', '', [
    PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
    PDO::ATTR_EMULATE_PREPARES => false,
]);
$d->exec('CREATE TEMPORARY TABLE w4 (id INTEGER AUTO_INCREMENT PRIMARY KEY, label VARCHAR(100))');
var_dump(pdo_drivers() === PDO::getAvailableDrivers(), extension_loaded('pdo_mysql'));
var_dump($d->getAttribute(PDO::ATTR_CONNECTION_STATUS));
var_dump($d->getAttribute(PDO::ATTR_EMULATE_PREPARES));
var_dump(str_contains($d->getAttribute(PDO::ATTR_SERVER_INFO), 'Uptime:'));
$s = $d->prepare('INSERT INTO w4(label) VALUES (:val)');
$s->execute(['val' => 'naïve']);
var_dump($d->lastInsertId(), $s->rowCount(), $d->getAttribute(PDO::ATTR_DRIVER_NAME));
$d->beginTransaction();
var_dump($d->inTransaction());
$s->execute(['val' => 'temporary']);
$d->rollBack();
$q = $d->query('SELECT id, label FROM w4');
var_dump($q->getColumnMeta(0), $q->getColumnMeta(1));
var_dump($q->rowCount(), $q->fetch(PDO::FETCH_ASSOC), $q->fetch(), $d->inTransaction());
$d->setAttribute(PDO::ATTR_EMULATE_PREPARES, true);
$q = $d->prepare('SELECT label FROM w4 WHERE id = ?');
$q->execute([1]);
var_dump($q->fetchColumn(), $d->quote("a'b"));
$d->exec("SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'");
var_dump($d->quote("a'b"));
