<?php
$base = '__BASE__';
class HeaderSink {
    public $lines = [];
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function header($ch, $line) {
        $text = rtrim($line, "\r\n");
        if (stripos($text, 'HTTP/') === 0 || stripos($text, 'X-') === 0 || stripos($text, 'Content-type') === 0) {
            $this->lines[] = $text;
        }
        return strlen($line);
    }
    public function __destruct() { echo "[", $this->name, " destructed]\n"; }
}
class SelfClearing {
    public function write($ch, $data) {
        // the handle lets this object go while it runs: it lives until the call returns
        curl_setopt($ch, CURLOPT_WRITEFUNCTION, null);
        echo "write returning ", strlen($data), "\n";
        return strlen($data);
    }
    public function __destruct() { echo "[self-clearing destructed]\n"; }
}
function first_line($text) {
    $end = strpos($text, "\r\n");
    return $end === false ? $text : substr($text, 0, $end);
}

echo "-- GET\n";
$ch = curl_init("$base/hello");
curl_setopt($ch, CURLOPT_RETURNTRANSFER, true);
var_dump(curl_exec($ch), curl_errno($ch), curl_error($ch), curl_getinfo($ch, CURLINFO_HTTP_CODE),
    curl_getinfo($ch, CURLINFO_CONTENT_TYPE), curl_getinfo($ch, CURLINFO_SIZE_DOWNLOAD),
    curl_getinfo($ch, CURLINFO_RESPONSE_CODE), curl_getinfo($ch)['http_code']);
curl_setopt($ch, CURLOPT_RETURNTRANSFER, false);
ob_start();
$result = curl_exec($ch);
$printed = ob_get_clean();
var_dump($result, strtoupper($printed));
curl_setopt($ch, CURLOPT_RETURNTRANSFER, true);
curl_setopt($ch, CURLOPT_HEADER, true);
curl_setopt($ch, CURLINFO_HEADER_OUT, true);
$response = curl_exec($ch);
var_dump(first_line($response), substr($response, strpos($response, "\r\n\r\n") + 4),
    first_line(curl_getinfo($ch, CURLINFO_HEADER_OUT)), curl_getinfo($ch, CURLINFO_HEADER_SIZE) > 0);
curl_setopt($ch, CURLOPT_HEADER, false);

echo "-- status and redirects\n";
curl_setopt($ch, CURLOPT_URL, "$base/missing");
var_dump(curl_exec($ch), curl_getinfo($ch, CURLINFO_HTTP_CODE));
curl_setopt($ch, CURLOPT_FAILONERROR, true);
var_dump(curl_exec($ch), curl_errno($ch), curl_getinfo($ch, CURLINFO_HTTP_CODE));
curl_setopt($ch, CURLOPT_FAILONERROR, false);
curl_setopt($ch, CURLOPT_URL, "$base/redirect");
var_dump(curl_exec($ch), curl_getinfo($ch, CURLINFO_HTTP_CODE));
curl_setopt($ch, CURLOPT_FOLLOWLOCATION, true);
$effective = curl_getinfo($ch, CURLINFO_EFFECTIVE_URL);
var_dump(curl_exec($ch), curl_getinfo($ch, CURLINFO_HTTP_CODE), curl_getinfo($ch, CURLINFO_REDIRECT_COUNT),
    substr(curl_getinfo($ch, CURLINFO_EFFECTIVE_URL), strlen($base)));

echo "-- POST and headers out\n";
$post = curl_init("$base/echo");
curl_setopt_array($post, [CURLOPT_RETURNTRANSFER => true, CURLOPT_POSTFIELDS => 'a=1&b=2',
    CURLOPT_HTTPHEADER => ['X-Custom: abc'], CURLOPT_USERAGENT => 'fixture/1.0']);
echo curl_exec($post), "\n";
curl_setopt($post, CURLOPT_POSTFIELDS, ['a' => '1', 'file' => new CURLStringFile('contents', 'name.txt', 'text/csv')]);
$echoed = curl_exec($post);
var_dump(strpos($echoed, "CT: multipart/form-data; boundary=") !== false,
    strpos($echoed, "name=\"a\"\r\n\r\n1\r\n") !== false,
    strpos($echoed, "name=\"file\"; filename=\"name.txt\"\r\nContent-Type: text/csv\r\n\r\ncontents\r\n") !== false);
curl_setopt($post, CURLOPT_POSTFIELDS, '');
curl_setopt($post, CURLOPT_CUSTOMREQUEST, 'PUT');
curl_setopt($post, CURLOPT_HTTPHEADER, []);
echo curl_exec($post), "\n";
$chunks = ['payload', ''];
$upload = curl_init("$base/echo");
curl_setopt_array($upload, [CURLOPT_RETURNTRANSFER => true, CURLOPT_UPLOAD => true, CURLOPT_INFILESIZE => 7,
    CURLOPT_READFUNCTION => function ($ch, $fd, $length) use (&$chunks) {
        echo "read ", var_export($fd, true), " ", $length > 6 ? 'room' : 'small', "\n";
        return array_shift($chunks);
    }]);
echo curl_exec($upload), "\n";
var_dump(curl_errno($upload));

echo "-- callbacks\n";
$cb = curl_init("$base/hello");
$body = '';
$sink = new HeaderSink('sink');
curl_setopt($cb, CURLOPT_WRITEFUNCTION, function ($ch, $data) use (&$body) {
    $body .= $data;
    var_dump($ch instanceof CurlHandle);
    return strlen($data);
});
curl_setopt($cb, CURLOPT_HEADERFUNCTION, [$sink, 'header']);
unset($sink);
$calls = 0;
curl_setopt($cb, CURLOPT_NOPROGRESS, false);
curl_setopt($cb, CURLOPT_XFERINFOFUNCTION, function ($ch, $dlTotal, $dlNow, $ulTotal, $ulNow) use (&$calls) {
    $calls++;
    return 0;
});
var_dump(curl_exec($cb), $body, $calls > 0);
curl_setopt($cb, CURLOPT_HEADERFUNCTION, null);
echo "header callback cleared\n";
curl_setopt($cb, CURLOPT_XFERINFOFUNCTION, function ($ch, $dlTotal, $dlNow, $ulTotal, $ulNow) { return 1; });
var_dump(curl_exec($cb), curl_errno($cb));
curl_setopt($cb, CURLOPT_NOPROGRESS, true);
$printer = new HeaderSink('printer');
curl_setopt($cb, CURLOPT_HEADERFUNCTION, [$printer, 'header']);
curl_setopt($cb, CURLOPT_WRITEFUNCTION, function ($ch, $data) { return 0; });
var_dump(curl_exec($cb), curl_errno($cb));
var_dump($printer->lines);
unset($printer);
unset($cb);
echo "callback handle freed\n";

echo "-- a callback that throws\n";
$thrower = curl_init("$base/hello");
$seen = 0;
curl_setopt($thrower, CURLOPT_WRITEFUNCTION, function ($ch, $data) use (&$seen) {
    $seen++;
    throw new Exception('stop at ' . strlen($data));
});
$headers = 0;
curl_setopt($thrower, CURLOPT_HEADERFUNCTION, function ($ch, $line) use (&$headers) {
    $headers++;
    return strlen($line);
});
try {
    var_dump(curl_exec($thrower));
    echo "not reached\n";
} catch (Exception $e) {
    echo "caught ", $e->getMessage(), "\n";
}
unset($e);
var_dump($seen, $headers > 0, curl_errno($thrower), curl_getinfo($thrower, CURLINFO_HTTP_CODE));
curl_setopt($thrower, CURLOPT_WRITEFUNCTION, function ($ch, $data) {
    curl_reset($ch);
    return strlen($data);
});
try {
    curl_exec($thrower);
    echo "not reached\n";
} catch (Error $e) {
    echo "caught ", $e->getMessage(), "\n";
}
unset($e);
curl_setopt($thrower, CURLOPT_HEADERFUNCTION, null);
curl_setopt($thrower, CURLOPT_RETURNTRANSFER, false);
curl_setopt($thrower, CURLOPT_WRITEFUNCTION, [new SelfClearing(), 'write']);
echo "self-clearing set\n";
var_dump(curl_exec($thrower));
echo "after self-clearing\n";

echo "-- multi\n";
$mh = curl_multi_init();
$one = curl_init("$base/hello");
$two = curl_init("$base/echo");
foreach ([$one, $two] as $handle) {
    curl_setopt($handle, CURLOPT_RETURNTRANSFER, true);
    curl_multi_add_handle($mh, $handle);
}
curl_setopt($one, CURLOPT_PRIVATE, 'one');
curl_setopt($two, CURLOPT_PRIVATE, 'two');
$running = null;
do {
    $status = curl_multi_exec($mh, $running);
    if ($running) {
        curl_multi_select($mh, 1.0);
    }
} while ($running && $status === CURLM_OK);
var_dump($status, $running);
$done = [];
while ($info = curl_multi_info_read($mh)) {
    $done[curl_getinfo($info['handle'], CURLINFO_PRIVATE)] = [$info['result'], curl_getinfo($info['handle'], CURLINFO_HTTP_CODE)];
}
ksort($done);
var_dump($done, curl_multi_getcontent($one), curl_multi_getcontent($two));
foreach ([$one, $two] as $handle) {
    curl_multi_remove_handle($mh, $handle);
}
unset($mh, $one, $two, $handle);

echo "-- left open\n";
$keep = curl_init("$base/hello");
curl_setopt($keep, CURLOPT_HEADERFUNCTION, [new HeaderSink('kept to the end'), 'header']);
echo "end\n";
