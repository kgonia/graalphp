<?php
// W3-3b: ext/curl's multi and share handles, CURLFile and CURLStringFile, and curl_version() through the shared core
// (CurlMulti, CurlShare, CurlCore, CurlInfo), the same on Truffle PHP and B1. Network-free: the transfers go to a
// closed loopback port; only libcurl-version-independent results are printed.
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

function show($file) {
    echo $file instanceof CURLStringFile ? 'CURLStringFile ' : 'CURLFile ', json_encode(get_object_vars($file)), "\n";
}

class Pusher {
    public function push($parent, $pushed, $headers) { return CURL_PUSH_DENY; }
}
class Name {
    public function __toString(): string { return 'from-object.txt'; }
}

echo "-- multi\n";
$mh = curl_multi_init();
var_dump($mh instanceof CurlMultiHandle, (int) $mh === spl_object_id($mh), curl_multi_errno($mh));
$h1 = curl_init('http://127.0.0.1:1/one');
$h2 = curl_init('http://127.0.0.1:1/two');
curl_setopt($h1, CURLOPT_RETURNTRANSFER, true);
curl_setopt($h1, CURLOPT_PRIVATE, 'one');
curl_setopt($h2, CURLOPT_PRIVATE, 'two');
var_dump(curl_multi_add_handle($mh, $h1), curl_multi_add_handle($mh, $h2), curl_multi_add_handle($mh, $h1));
var_dump(curl_multi_errno($mh), curl_multi_strerror(curl_multi_errno($mh)));
var_dump(count(curl_multi_get_handles($mh)), curl_multi_get_handles($mh)[0] === $h1);
attempt('add string', function () use ($mh) { return curl_multi_add_handle($mh, 'x'); });
attempt('add multi', function () use ($mh) { return curl_multi_add_handle($mh, $mh); });
attempt('exec string', function () { $running = 0; return curl_multi_exec('x', $running); });
attempt('setopt pipelining', function () use ($mh) { return curl_multi_setopt($mh, CURLMOPT_PIPELINING, CURLPIPE_MULTIPLEX); });
attempt('setopt maxconnects', function () use ($mh) { return curl_multi_setopt($mh, CURLMOPT_MAXCONNECTS, 4); });
attempt('setopt unknown', function () use ($mh) { return curl_multi_setopt($mh, 99999, 1); });
attempt('push missing', function () use ($mh) { return curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, 'no_such_function'); });
attempt('push method', function () use ($mh) { return curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, [new Pusher(), 'push']); });
attempt('push closure', function () use ($mh) { return curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, function ($p, $c, $h) { return CURL_PUSH_OK; }); });
attempt('push null', function () use ($mh) { return curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, null); });
$running = null;
do {
    $status = curl_multi_exec($mh, $running);
    if ($running) {
        curl_multi_select($mh, 0.5);
    }
} while ($running && $status === CURLM_OK);
var_dump($status, $running);
$done = [];
$queued = null;
while ($msg = curl_multi_info_read($mh, $queued)) {
    $done[curl_getinfo($msg['handle'], CURLINFO_PRIVATE)] = [$msg['msg'] === CURLMSG_DONE, $msg['result'],
        curl_errno($msg['handle']), $queued >= 0];
}
ksort($done);
var_dump($done);
var_dump(curl_multi_info_read($mh), $queued);
var_dump(curl_multi_getcontent($h1), curl_multi_getcontent($h2));
var_dump(curl_multi_remove_handle($mh, $h2), count(curl_multi_get_handles($mh)));
unset($h1);
echo "h1 kept by the multi handle\n";
var_dump(curl_getinfo(curl_multi_get_handles($mh)[0], CURLINFO_PRIVATE));
attempt('remove string', function () use ($mh) { return curl_multi_remove_handle($mh, 'x'); });
var_dump(curl_multi_close($mh));
echo "multi closed\n";
unset($mh);
echo "multi freed\n";
foreach ([0, 1, 2, 7, 8, 99] as $code) {
    echo 'multi strerror ', $code, ': ', curl_multi_strerror($code), "\n";
}

echo "-- share\n";
$sh = curl_share_init();
var_dump($sh instanceof CurlShareHandle, curl_share_errno($sh));
attempt('share dns', function () use ($sh) { return curl_share_setopt($sh, CURLSHOPT_SHARE, CURL_LOCK_DATA_DNS); });
attempt('share cookie', function () use ($sh) { return curl_share_setopt($sh, CURLSHOPT_SHARE, CURL_LOCK_DATA_COOKIE); });
attempt('unshare cookie', function () use ($sh) { return curl_share_setopt($sh, CURLSHOPT_UNSHARE, CURL_LOCK_DATA_COOKIE); });
attempt('share unknown', function () use ($sh) { return curl_share_setopt($sh, 99999, 1); });
attempt('share string', function () { return curl_share_setopt('x', CURLSHOPT_SHARE, 1); });
attempt('share bad value', function () use ($sh) { return curl_share_setopt($sh, CURLSHOPT_SHARE, 99); });
var_dump(curl_share_errno($sh), curl_share_strerror(curl_share_errno($sh)));
$user = curl_init('http://127.0.0.1:1/shared');
var_dump(curl_setopt($user, CURLOPT_SHARE, $sh));
attempt('share close', function () use ($sh) { return curl_share_close($sh); });
unset($sh);
echo "share kept by the easy handle\n";
curl_setopt($user, CURLOPT_RETURNTRANSFER, true);
var_dump(curl_exec($user), curl_errno($user));
unset($user);
echo "easy freed\n";
attempt('new CurlSharePersistentHandle', function () { return new CurlSharePersistentHandle(); });

echo "-- CURLFile\n";
$file = new CURLFile('a.txt');
show($file);
var_dump($file->getFilename(), $file->getMimeType(), $file->getPostFilename());
$file->setMimeType('text/plain');
$file->setPostFilename('b.txt');
var_dump($file->getMimeType(), $file->getPostFilename(), $file->name, $file->mime, $file->postname);
$file->name = 'changed.txt';
var_dump($file->getFilename());
show(new CURLFile('c.txt', 'image/png', 'd.png'));
show(curl_file_create('e.txt', null, 'f.txt'));
show(curl_file_create(new Name()));
attempt('new CURLFile()', function () { return new CURLFile(); });
attempt('new CURLFile nul', function () { return new CURLFile("a\0b"); });
attempt('new CURLFile array', function () { return new CURLFile([]); });
attempt('new CURLFile mime array', function () { return new CURLFile('a', []); });
attempt('new CURLFile too many', function () { return new CURLFile('a', 'b', 'c', 'd'); });
attempt('curl_file_create()', function () { return curl_file_create(); });
attempt('curl_file_create nul', function () { return curl_file_create("a\0b"); });
attempt('setMimeType array', function () use ($file) { return $file->setMimeType([]); });
attempt('setMimeType none', function () use ($file) { return $file->setMimeType(); });
attempt('getFilename extra', function () use ($file) { return $file->getFilename(1); });
var_dump($file->setPostFilename(new Name()), $file->getPostFilename());
$string = new CURLStringFile('contents', 'name.txt');
show($string);
show(new CURLStringFile('a', 'b', 'text/csv'));
attempt('new CURLStringFile one', function () { return new CURLStringFile('a'); });
attempt('new CURLStringFile array', function () { return new CURLStringFile('a', []); });
$post = curl_init();
var_dump(curl_setopt($post, CURLOPT_POSTFIELDS, ['s' => $string, 'list' => 'x', 'n' => 3]));
var_dump(curl_setopt($post, CURLOPT_POSTFIELDS, ['bad' => [1, 2]]));
var_dump(curl_setopt($post, CURLOPT_POSTFIELDS, ['obj' => new Name()]));

echo "-- version\n";
$v = curl_version();
foreach (['version_number', 'age', 'features', 'ssl_version_number', 'version', 'host', 'ssl_version',
          'libz_version', 'protocols', 'feature_list'] as $key) {
    echo $key, ': ', gettype($v[$key]), "\n";
}
var_dump($v['version_number'] > 0x080000, in_array('http', $v['protocols']), in_array('file', $v['protocols']),
    isset($v['feature_list']['IPv6']), $v['age'] >= 10);
echo "done\n";
