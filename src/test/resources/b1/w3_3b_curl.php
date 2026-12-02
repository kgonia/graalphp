<?php
// W3-3b: ext/curl's easy handles through the shared core (CurlCore, CurlOptions, CurlInfo), the same on Truffle PHP
// and B1. Network-free and independent of libcurl's version: no transfer reaches a server (a closed loopback port
// and URLs libcurl refuses), only stable getinfo keys, strerror texts and error codes are printed.
function attempt($label, $f) {
    // one class per catch (B1 lowers a try with a single catch), the most derived innermost
    try { try { try { try { try {
        $result = $f();
        echo $label, ': ', var_export($result, true), "\n";
    } catch (ArgumentCountError $e) { echo $label, ': ArgumentCountError: ', $e->getMessage(), "\n"; }
    } catch (TypeError $e) { echo $label, ': TypeError: ', $e->getMessage(), "\n"; }
    } catch (ValueError $e) { echo $label, ': ValueError: ', $e->getMessage(), "\n"; }
    } catch (Error $e) { echo $label, ': Error: ', $e->getMessage(), "\n"; }
    } catch (Exception $e) { echo $label, ': Exception: ', $e->getMessage(), "\n"; }
}

class Writer {
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function write($ch, $data) { return strlen($data); }
    public function __destruct() { echo "[", $this->name, " destructed]\n"; }
}
class Url {
    public function __toString(): string { return 'http://127.0.0.1:1/from-object'; }
}

echo "-- lifecycle\n";
var_dump(extension_loaded('curl'), extension_loaded('cURL'), function_exists('curl_multi_exec'));
$ch = curl_init();
var_dump($ch instanceof CurlHandle, (int) $ch === spl_object_id($ch));
attempt('new CurlHandle', function () { return new CurlHandle(); });
attempt('new CurlMultiHandle', function () { return new CurlMultiHandle(); });
attempt('new CurlShareHandle', function () { return new CurlShareHandle(); });
attempt('curl_init(int)', function () { return curl_getinfo(curl_init(12), CURLINFO_EFFECTIVE_URL); });
attempt('curl_init(object)', function () { return curl_getinfo(curl_init(new Url()), CURLINFO_EFFECTIVE_URL); });
attempt('curl_init(null)', function () { return curl_getinfo(curl_init(null), CURLINFO_EFFECTIVE_URL); });
attempt('curl_init(array)', function () { return curl_init([]); });
attempt('curl_errno(string)', function () { return curl_errno('x'); });
attempt('curl_close', function () use ($ch) { return curl_close($ch); });
var_dump(curl_errno($ch), curl_error($ch));

echo "-- setopt\n";
attempt('URL', function () use ($ch) { return curl_setopt($ch, CURLOPT_URL, 'http://127.0.0.1:1/a'); });
var_dump(curl_getinfo($ch, CURLINFO_EFFECTIVE_URL));
attempt('RETURNTRANSFER', function () use ($ch) { return curl_setopt($ch, CURLOPT_RETURNTRANSFER, true); });
attempt('TIMEOUT string', function () use ($ch) { return curl_setopt($ch, CURLOPT_TIMEOUT, '5'); });
attempt('FOLLOWLOCATION', function () use ($ch) { return curl_setopt($ch, CURLOPT_FOLLOWLOCATION, 1); });
attempt('HTTPHEADER', function () use ($ch) { return curl_setopt($ch, CURLOPT_HTTPHEADER, ['X-A: 1', 'X-B: 2']); });
attempt('HTTPHEADER string', function () use ($ch) { return curl_setopt($ch, CURLOPT_HTTPHEADER, 'X-A: 1'); });
attempt('USERAGENT', function () use ($ch) { return curl_setopt($ch, CURLOPT_USERAGENT, 'fixture/1.0'); });
attempt('USERAGENT null', function () use ($ch) { return curl_setopt($ch, CURLOPT_USERAGENT, null); });
attempt('ENCODING null', function () use ($ch) { return curl_setopt($ch, CURLOPT_ENCODING, null); });
attempt('URL array', function () use ($ch) { return curl_setopt($ch, CURLOPT_URL, []); });
attempt('URL nul', function () use ($ch) { return curl_setopt($ch, CURLOPT_URL, "http://a\0b"); });
attempt('POSTFIELDS string', function () use ($ch) { return curl_setopt($ch, CURLOPT_POSTFIELDS, 'a=1&b=2'); });
attempt('POSTFIELDS array', function () use ($ch) { return curl_setopt($ch, CURLOPT_POSTFIELDS, ['a' => '1', 'b' => 2]); });
attempt('POSTFIELDS empty', function () use ($ch) { return curl_setopt($ch, CURLOPT_POSTFIELDS, []); });
attempt('POSTFIELDS string file', function () use ($ch) { return curl_setopt($ch, CURLOPT_POSTFIELDS, ['f' => new CURLStringFile('data', 'a.txt')]); });
attempt('unknown option', function () use ($ch) { return curl_setopt($ch, 99999, 1); });
attempt('option string', function () use ($ch) { return curl_setopt($ch, 'x', 1); });
attempt('SAFE_UPLOAD false', function () use ($ch) { return curl_setopt($ch, CURLOPT_SAFE_UPLOAD, false); });
attempt('SAFE_UPLOAD true', function () use ($ch) { return curl_setopt($ch, CURLOPT_SAFE_UPLOAD, true); });
attempt('SSL_VERIFYHOST 1', function () use ($ch) { return curl_setopt($ch, CURLOPT_SSL_VERIFYHOST, 1); });
attempt('SSL_VERIFYHOST 2', function () use ($ch) { return curl_setopt($ch, CURLOPT_SSL_VERIFYHOST, 2); });
attempt('FILE string', function () use ($ch) { return curl_setopt($ch, CURLOPT_FILE, 'x'); });
attempt('FILE null', function () use ($ch) { return curl_setopt($ch, CURLOPT_FILE, null); });
attempt('SHARE string', function () use ($ch) { return curl_setopt($ch, CURLOPT_SHARE, 'x'); });
attempt('setopt_array', function () use ($ch) { return curl_setopt_array($ch, [CURLOPT_URL => 'http://127.0.0.1:1/b', CURLOPT_HEADER => false]); });
var_dump(curl_getinfo($ch, CURLINFO_EFFECTIVE_URL));
attempt('setopt_array string key', function () use ($ch) { return curl_setopt_array($ch, ['url' => 'x']); });
attempt('setopt_array unknown', function () use ($ch) { return curl_setopt_array($ch, [CURLOPT_HEADER => false, 99999 => 1, CURLOPT_URL => 'never']); });
var_dump(curl_getinfo($ch, CURLINFO_EFFECTIVE_URL));
attempt('setopt_array stops at false', function () use ($ch) { return curl_setopt_array($ch, [CURLOPT_URL => 'http://127.0.0.1:1/c', CURLOPT_FILE => null, CURLOPT_HEADER => 1]); });
attempt('setopt_array not array', function () use ($ch) { return curl_setopt_array($ch, 'x'); });

echo "-- callbacks checked when set\n";
attempt('WRITEFUNCTION missing', function () use ($ch) { return curl_setopt($ch, CURLOPT_WRITEFUNCTION, 'no_such_function'); });
attempt('WRITEFUNCTION int', function () use ($ch) { return curl_setopt($ch, CURLOPT_WRITEFUNCTION, 12); });
$probe = new Writer('probe');
attempt('HEADERFUNCTION method', function () use ($ch, $probe) { return curl_setopt($ch, CURLOPT_HEADERFUNCTION, [$probe, 'nope']); });
unset($probe);
attempt('PROGRESSFUNCTION array', function () use ($ch) { return curl_setopt($ch, CURLOPT_PROGRESSFUNCTION, [1, 2, 3]); });
attempt('XFERINFOFUNCTION class', function () use ($ch) { return curl_setopt($ch, CURLOPT_XFERINFOFUNCTION, 'NoSuchClass::m'); });
attempt('READFUNCTION closure', function () use ($ch) { return curl_setopt($ch, CURLOPT_READFUNCTION, function ($ch, $fd, $n) { return ''; }); });
attempt('WRITEFUNCTION builtin', function () use ($ch) { return curl_setopt($ch, CURLOPT_WRITEFUNCTION, 'strlen'); });
attempt('WRITEFUNCTION null', function () use ($ch) { return curl_setopt($ch, CURLOPT_WRITEFUNCTION, null); });
attempt('setopt_array callback', function () use ($ch) { return curl_setopt_array($ch, [CURLOPT_HEADERFUNCTION => 'no_such_function']); });

echo "-- getinfo\n";
$fresh = curl_init('http://127.0.0.1:1/fresh');
$info = curl_getinfo($fresh);
foreach (['url', 'content_type', 'http_code', 'header_size', 'request_size', 'filetime', 'ssl_verify_result',
          'redirect_count', 'total_time', 'namelookup_time', 'connect_time', 'pretransfer_time', 'size_upload',
          'size_download', 'speed_download', 'speed_upload', 'download_content_length', 'upload_content_length',
          'starttransfer_time', 'redirect_time', 'redirect_url', 'primary_ip', 'certinfo', 'primary_port',
          'local_ip', 'local_port'] as $key) {
    echo $key, ' => ', var_export($info[$key], true), "\n";
}
var_dump(isset($info['request_header']));
var_dump(curl_getinfo($fresh, CURLINFO_HTTP_CODE), curl_getinfo($fresh, CURLINFO_CONTENT_TYPE),
    curl_getinfo($fresh, CURLINFO_PRIVATE), curl_getinfo($fresh, CURLINFO_HEADER_OUT),
    curl_getinfo($fresh, CURLINFO_REDIRECT_COUNT), curl_getinfo($fresh, CURLINFO_TOTAL_TIME));
attempt('getinfo null', function () use ($fresh, $info) { return count(curl_getinfo($fresh, null)) === count($info); });
attempt('getinfo unknown', function () use ($fresh) { return curl_getinfo($fresh, 12345); });

echo "-- errors\n";
$bad = curl_init();
curl_setopt($bad, CURLOPT_RETURNTRANSFER, true);
var_dump(curl_exec($bad), curl_errno($bad));
curl_setopt($bad, CURLOPT_URL, 'nosuchscheme://example/');
var_dump(curl_exec($bad), curl_errno($bad));
curl_setopt($bad, CURLOPT_URL, 'http://127.0.0.1:1/closed');
curl_setopt($bad, CURLOPT_CONNECTTIMEOUT, 10);
var_dump(curl_exec($bad), curl_errno($bad), curl_error($bad) !== '');
var_dump(curl_getinfo($bad, CURLINFO_HTTP_CODE), curl_getinfo($bad, CURLINFO_EFFECTIVE_URL));
curl_reset($bad);
var_dump(curl_errno($bad), curl_error($bad) !== '');
foreach ([0, 1, 3, 6, 7, 28, -1, 9999] as $code) {
    echo $code, ': ', curl_strerror($code), "\n";
}
foreach ([0, 1, 2, 3, 4] as $code) {
    echo 'multi ', $code, ': ', curl_multi_strerror($code), "\n";
}
foreach ([0, 1, 2, 3] as $code) {
    echo 'share ', $code, ': ', curl_share_strerror($code), "\n";
}

echo "-- escape\n";
var_dump(curl_escape($fresh, "a b&c/d?e=f\u{e9}"), curl_unescape($fresh, 'a%20b%26c%2Fd%3Fe%3Df%C3%A9'));
var_dump(curl_escape($fresh, ''), curl_unescape($fresh, '%zz%41+'), curl_escape($fresh, "\0~-._"));
attempt('escape object', function () use ($fresh) { return curl_escape($fresh, new Url()); });
attempt('escape array', function () use ($fresh) { return curl_escape($fresh, []); });

echo "-- pause and upkeep\n";
var_dump(curl_upkeep($fresh));

echo "-- copy\n";
curl_setopt($fresh, CURLOPT_PRIVATE, 'kept');
$dup = curl_copy_handle($fresh);
var_dump(curl_getinfo($dup, CURLINFO_EFFECTIVE_URL), curl_getinfo($dup, CURLINFO_PRIVATE));
curl_setopt($dup, CURLOPT_URL, 'http://127.0.0.1:1/dup');
var_dump(curl_getinfo($dup, CURLINFO_EFFECTIVE_URL), curl_getinfo($fresh, CURLINFO_EFFECTIVE_URL));
attempt('copy string', function () { return curl_copy_handle('x'); });
attempt('setopt multi', function () { return curl_setopt(curl_multi_init(), CURLOPT_URL, 'x'); });

echo "-- end\n";
unset($ch);
echo "done\n";
