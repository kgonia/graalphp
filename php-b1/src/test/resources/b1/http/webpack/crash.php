<?php
// W5-7 R1: a request that holds its session file's lock when a host failure ends it (gzopen is one B1 declines);
// the lock goes with the broken worker at once (W5WebPackTest)
session_start();
$_SESSION['n'] = ($_SESSION['n'] ?? 0) + 1;
if (isset($_GET['crash'])) gzopen('/nonexistent.gz', 'r');
echo $_SESSION['n'], "\n";
