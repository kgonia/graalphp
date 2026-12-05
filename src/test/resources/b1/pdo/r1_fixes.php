<?php
function checkBinaryAndDynamicTypes(PDO $db): void {
    // P0-1: Non-UTF-8 byte strings end-to-end (PARAM_LOB, PARAM_STR, execute([...]), SQL text, quote()+exec())
    $db->exec('CREATE TABLE b(id INTEGER PRIMARY KEY, typed BLOB, untyped, txt TEXT)');
    $bin = "\x00\xff\xfe\x80abc\xc3\x28";
    $s = $db->prepare('INSERT INTO b(typed, untyped, txt) VALUES (?, ?, ?)');
    $s->bindValue(1, $bin, PDO::PARAM_LOB);
    $s->bindValue(2, $bin, PDO::PARAM_LOB);
    $s->bindValue(3, $bin, PDO::PARAM_STR);
    $s->execute();
    $s = $db->prepare('INSERT INTO b(typed, untyped, txt) VALUES (?, ?, ?)');
    $s->execute([$bin, $bin, $bin]);
    foreach ($db->query('SELECT typed, untyped, txt, typeof(typed) t1, typeof(untyped) t2, typeof(txt) t3, length(typed) l1, hex(untyped) h2, hex(txt) h3 FROM b ORDER BY id', PDO::FETCH_ASSOC) as $row) {
        foreach (['typed', 'untyped', 'txt'] as $k) {
            echo $k, ' ', bin2hex($row[$k]), ' ', ($row[$k] === $bin ? 'SAME' : 'CHANGED'), "\n";
        }
        echo $row['t1'], ',', $row['t2'], ',', $row['t3'], ',', $row['l1'], ',', $row['h2'], ',', $row['h3'], "\n";
    }
    echo 'sql_byte=', bin2hex($db->query("SELECT '\xe9'")->fetchColumn()), "\n";
    $q = $db->quote("\xe9t\xe9");
    echo 'quote_hex=', bin2hex($q), "\n";
    $db->exec('INSERT INTO b(txt) VALUES (' . $q . ')');
    echo 'exec_quote=', bin2hex($db->query('SELECT txt FROM b ORDER BY id DESC LIMIT 1')->fetchColumn()), "\n";

    // P1-2: SQLite BLOB read from dynamically typed / untyped column
    $db->exec('CREATE TABLE m(v)');
    $db->exec("INSERT INTO m VALUES ('text'), (x'00ff'), (1)");
    foreach ($db->query('SELECT v FROM m', PDO::FETCH_COLUMN, 0) as $v) {
        echo gettype($v), ':', (is_string($v) ? bin2hex($v) : $v), "\n";
    }
}

function checkConnectAndLobStreams(PDO $db): void {
    // P1-3: SQLite connection-failure exception format & int errno code
    try {
        new PDO('sqlite:/nonexistent_w4_r1_dir/missing.db');
    } catch (PDOException $e) {
        var_dump($e->getCode(), $e->getMessage(), $e->errorInfo);
    }

    // P1-4: PDO::PARAM_LOB stream resources (bindParam, bindValue, bindColumn)
    $fp = fopen('php://memory', 'w+');
    fwrite($fp, "\x01\x02\xff");
    rewind($fp);
    $s = $db->prepare('SELECT hex(?)');
    $s->bindParam(1, $fp, PDO::PARAM_LOB);
    $s->execute();
    var_dump($s->fetchColumn(), is_resource($fp), bin2hex($fp));

    $fp2 = fopen('php://memory', 'w+');
    fwrite($fp2, "\x03\x04\xfe");
    rewind($fp2);
    $s = $db->prepare('SELECT hex(?)');
    $s->bindValue(1, $fp2, PDO::PARAM_LOB);
    $s->execute();
    var_dump($s->fetchColumn(), is_resource($fp2));
    fclose($fp2);

    $s = $db->query('SELECT typed FROM b WHERE id = 1');
    $s->bindColumn(1, $lob, PDO::PARAM_LOB);
    $s->fetch(PDO::FETCH_BOUND);
    var_dump(is_resource($lob), stream_get_meta_data($lob), bin2hex(stream_get_contents($lob)));
    $lob = null;
}

function checkKeyPairCaseAttributesAndCwd(PDO $db): void {
    // P1-5: FETCH_KEY_PAIR with non-integer keys (float, null, numeric string)
    $db->exec('CREATE TABLE kp(k, v)');
    $db->exec("INSERT INTO kp VALUES (1.5, 'ann'), (-0.25, 'dee'), (NULL, 'cy'), (2, 'bob'), ('08', 'oct')");
    var_dump($db->query('SELECT k, v FROM kp')->fetchAll(PDO::FETCH_KEY_PAIR));
    var_dump($db->query('SELECT k, v FROM kp LIMIT 1')->fetch(PDO::FETCH_KEY_PAIR));

    // P2-1: PDOStatement::execute(?array) TypeError message
    try {
        $db->prepare('SELECT 1')->execute('x');
    } catch (TypeError $e) {
        echo get_class($e), ': ', $e->getMessage(), "\n";
    }

    // P2-7: ATTR_CASE ASCII-only case folding
    $db->setAttribute(PDO::ATTR_CASE, PDO::CASE_LOWER);
    var_dump($db->query('SELECT 1 AS "MixedCase", 2 AS "ÄbcSS"')->fetch(PDO::FETCH_ASSOC));
    $db->setAttribute(PDO::ATTR_CASE, PDO::CASE_UPPER);
    var_dump($db->query('SELECT 1 AS "MixedCase", 2 AS "straße", 3 AS "ı"')->fetch(PDO::FETCH_ASSOC));
    $db->setAttribute(PDO::ATTR_CASE, PDO::CASE_NATURAL);

    // P2-8: setAttribute TypeError on invalid attribute value types
    foreach ([[PDO::ATTR_ERRMODE, 'x'], [PDO::ATTR_STRINGIFY_FETCHES, 'x']] as [$attr, $bad]) {
        try {
            $db->setAttribute($attr, $bad);
        } catch (TypeError $e) {
            echo get_class($e), ': ', $e->getMessage(), "\n";
        }
    }
    var_dump($db->getAttribute(PDO::ATTR_ERRMODE));

    // P2-10: Relative SQLite DSN resolved against request chdir()
    $origCwd = getcwd();
    $sub = sys_get_temp_dir() . '/w4_pdo_r1_cwd_' . bin2hex(random_bytes(6));
    @mkdir($sub);
    chdir($sub);
    @unlink("$sub/rel_r1.db");
    $relDb = new PDO('sqlite:rel_r1.db');
    $relDb->exec('CREATE TABLE t(x)');
    $relDb->exec("INSERT INTO t VALUES ('ok')");
    var_dump($relDb->query('SELECT x FROM t')->fetchColumn());
    $relDb = null;
    var_dump(file_exists("$sub/rel_r1.db"), file_exists('rel_r1.db'));
    chdir($origCwd);
    @unlink("$sub/rel_r1.db");
    @rmdir($sub);
}

$db = new PDO('sqlite::memory:', null, null, [PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION]);
checkBinaryAndDynamicTypes($db);
checkConnectAndLobStreams($db);
checkKeyPairCaseAttributesAndCwd($db);
