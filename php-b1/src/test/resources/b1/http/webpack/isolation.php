<?php
// W5-7 R1: what a request leaves behind (OpenSSL's error queue, session.* settings) the next request on the same
// worker doesn't see (W5WebPackTest)
// a closure: the worker requires this file again on each request
$state = function () {
    $params = session_get_cookie_params();
    return [
        'name' => session_name(),
        'path' => session_save_path(),
        'lifetime' => $params['lifetime'],
        'domain' => $params['domain'],
        'limiter' => session_cache_limiter(),
        'serializer' => ini_get('session.serialize_handler'),
    ];
};
$seen = $state();
$seen['error'] = openssl_error_string();
if (isset($_GET['dirty'])) {
    @openssl_decrypt('AAAAAAAAAAAAAAAAAAAAAA==', 'aes-128-cbc', 'k', 0, str_repeat("\0", 16));
    session_name('TENANT');
    session_save_path('/elsewhere');
    session_set_cookie_params(['lifetime' => 99, 'domain' => 'evil.example']);
    session_cache_limiter('public');
    ini_set('session.serialize_handler', 'php_serialize');
}
echo json_encode(['seen' => $seen, 'left' => $state()]), "\n";
