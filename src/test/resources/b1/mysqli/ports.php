<?php
// mysqli's port as mysqlnd writes it (an unsigned int, "tcp://host:%u"): one past 65535 fails the stream
// layer's parse_port, before any connection (W3-3b Slice 3).
mysqli_report(MYSQLI_REPORT_OFF);
$host = '127.0.0.1';
foreach ([70000, -1, 3307 + 65536] as $port) {
    $db = mysqli_connect($host, 'wp', 'wp', 'wordpress', $port);
    echo $port, ': ', $db ? 'connected' : mysqli_connect_errno(), "\n";
}
