<?php
echo json_encode([
    'method' => $_SERVER['REQUEST_METHOD'],
    'get' => $_GET,
    'post' => $_POST,
    'cookie' => $_COOKIE,
    'request' => $_REQUEST,
    'input' => file_get_contents('php://input'),
    'query' => $_SERVER['QUERY_STRING'] ?? null,
    'sapi' => PHP_SAPI,
    'script' => $_SERVER['SCRIPT_NAME'],
]), "\n";
