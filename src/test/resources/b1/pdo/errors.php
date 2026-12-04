<?php
$d = new PDO('sqlite::memory:');
$d->exec('CREATE TABLE items (id INTEGER PRIMARY KEY, name TEXT UNIQUE)');
var_dump($d->inTransaction(), $d->beginTransaction(), $d->inTransaction());
$d->exec("INSERT INTO items(name) VALUES ('keep')");
var_dump($d->commit(), $d->inTransaction());
$d->beginTransaction();
$d->exec("INSERT INTO items(name) VALUES ('discard')");
var_dump($d->rollBack(), $d->query('SELECT count(*) FROM items')->fetchColumn());
try { $d->rollBack(); } catch (RuntimeException $e) { var_dump(get_class($e), $e->getMessage(), $e->getCode(), $e->errorInfo); }
$s = $d->prepare('INSERT INTO items(name) VALUES (?)');
try { $s->execute(['keep']); } catch (PDOException $e) { var_dump($e instanceof RuntimeException, $e->getCode(), $e->getMessage(), $e->errorInfo); }
var_dump($s->errorCode(), $s->errorInfo());
$d->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_SILENT);
var_dump($d->prepare('SELECT * FROM missing'), $d->errorInfo());
$d->setAttribute(PDO::ATTR_ERRMODE, PDO::ERRMODE_WARNING);
set_error_handler(function ($level, $msg) { echo "$level $msg\n"; return true; });
var_dump($d->exec('DROP TABLE missing'), $d->errorCode());
restore_error_handler();
var_dump($d->exec("DELETE FROM items"), $d->errorInfo());
