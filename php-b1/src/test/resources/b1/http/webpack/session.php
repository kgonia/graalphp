<?php
// W5-7: a session counter, a cookie and the request's headers (W5WebPackTest)
$before = isset($_SESSION) ? 'set' : 'unset';
session_start();
$_SESSION['n'] = ($_SESSION['n'] ?? 0) + 1;
if (isset($_GET['tag'])) $_SESSION['tag'] = $_GET['tag'];
setcookie('pref', 'a b', ['samesite' => 'Lax', 'httponly' => true]);
$headers = getallheaders();
echo json_encode([
    'before' => $before,
    'n' => $_SESSION['n'],
    'tag' => $_SESSION['tag'] ?? null,
    'id' => strlen(session_id()),
    'custom' => $headers['X-Custom-Thing'] ?? null,
    'type' => $headers['Content-Type'] ?? null,
]), "\n";
