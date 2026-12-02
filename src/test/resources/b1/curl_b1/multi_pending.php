<?php
// ext/curl's multi handles with an exception pending (W3-3b Slice 3): curl_multi_exec() chains the old
// $still_running's destructor exception onto a callback's, and later transfers run their callbacks again;
// curl_multi_close() walks its handles while a warning's output handler removes one. The .stdout is PHP 8.5.13's
// with -d zend.exception_ignore_args=1 (php.ini-production's value): B1's exceptions record no arguments of an
// internal function's frame, which with the CLI default would keep the old $still_running alive in the trace.
class D {
    public $name;
    public $throws;
    public function __construct($name, $throws = false) { $this->name = $name; $this->throws = $throws; }
    public function __destruct() {
        echo "[{$this->name} destructed]\n";
        if ($this->throws) {
            throw new Exception("{$this->name} threw");
        }
    }
}
function file_url($path) { return 'file://' . (DIRECTORY_SEPARATOR === chr(92) ? '/' . strtr($path, chr(92), '/') : $path); }
function chain($e) {
    $messages = [];
    for (; $e; $e = $e->getPrevious()) {
        $messages[] = $e->getMessage();
    }
    return implode(' <- ', $messages);
}
$file = tempnam(sys_get_temp_dir(), 'c');
file_put_contents($file, "contents\n");

echo "-- curl_multi_exec\n";
$mh = curl_multi_init();
$ch = curl_init(file_url($file));
curl_setopt($ch, CURLOPT_WRITEFUNCTION, function ($ch, $data) { throw new Exception('callback'); });
curl_multi_add_handle($mh, $ch);
$running = new D('running', true);
try {
    do {
        curl_multi_exec($mh, $running);
    } while ($running > 0);
} catch (Exception $e) {
    echo 'caught: ', chain($e), "\n";
}
var_dump($running);
curl_multi_remove_handle($mh, $ch);
$ok = curl_init(file_url($file));
curl_setopt($ok, CURLOPT_WRITEFUNCTION, function ($ch, $data) { echo "write: $data"; return strlen($data); });
var_dump(curl_exec($ok));

echo "-- curl_multi_remove_handle\n";
$private = curl_init(file_url($file));
curl_setopt($private, CURLOPT_PRIVATE, new D('private', true));
curl_multi_add_handle($mh, $private);
unset($private);
$handles = curl_multi_get_handles($mh);
$last = $handles[count($handles) - 1];
unset($handles);
try {
    var_dump(curl_multi_remove_handle($mh, $last));
    echo "removed\n";
    unset($last);
} catch (Exception $e) {
    echo 'caught: ', chain($e), "\n";
}

echo "-- curl_multi_close\n";
$mh2 = curl_multi_init();
$gone = fopen('php://memory', 'w+');
$a = curl_init(file_url($file));
curl_setopt($a, CURLOPT_FILE, $gone);
$b = curl_init(file_url($file));
curl_multi_add_handle($mh2, $a);
curl_multi_add_handle($mh2, $b);
fclose($gone);
ob_start(function ($buffer) {
    global $mh2, $b;
    if (str_contains($buffer, 'gone away') && $b) {
        curl_multi_remove_handle($mh2, $b);
        $b = null;
    }
    return $buffer;
}, 1);
curl_multi_close($mh2);
ob_end_flush();
echo "\nclosed\n";
var_dump(count(curl_multi_get_handles($mh2)));
unset($a, $b, $mh2, $mh, $ch, $ok);
unlink($file);
echo "done\n";
