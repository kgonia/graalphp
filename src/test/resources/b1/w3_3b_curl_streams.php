<?php
// ext/curl with B1's streams and its D17 holds (W3-3b Slice 3): curl_copy_handle() frees the exception its copy
// threw (and what it holds) before warning; curl_close()/curl_getinfo() hold their handle across the notice an
// output handler drops it in; CURLOPT_FILE, CURLOPT_INFILE and CURLFile go through the stream layer.
class D {
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function __destruct() { echo "[{$this->name} destructed]\n"; }
}
class S {
    public $n = 0;
    public function __toString(): string {
        if (++$this->n > 1) {
            thrower(new D('trace arg'));
        }
        return "s";
    }
}
function thrower($d) { throw new Exception("from __toString"); }
function file_url($path) { return 'file://' . (DIRECTORY_SEPARATOR === chr(92) ? '/' . strtr($path, chr(92), '/') : $path); }

echo "-- curl_copy_handle\n";
$ch = curl_init();
var_dump(curl_setopt($ch, CURLOPT_POSTFIELDS, ['f' => new CURLStringFile('data', 'p.txt'), 'x' => new S()]));
var_dump(curl_copy_handle($ch));
echo "after copy\n";
unset($ch);

echo "-- curl_close and curl_getinfo hold the handle\n";
$ch = curl_init();
curl_setopt($ch, CURLOPT_PRIVATE, new D('private'));
ob_start(function ($buffer) { global $ch; $ch = null; return $buffer; }, 1);
curl_close($ch);
echo "after close\n";
ob_end_flush();
$ch = curl_init();
curl_setopt($ch, CURLOPT_PRIVATE, new D('private 2'));
ob_start(function ($buffer) { global $ch; $ch = null; return $buffer; }, 1);
var_dump(curl_getinfo($ch, 1.5));
echo "after getinfo\n";
ob_end_flush();

echo "-- streams\n";
$file = tempnam(sys_get_temp_dir(), 'c');
file_put_contents($file, "hello from a file\n");
$url = file_url($file);
$ch = curl_init($url);
$out = fopen('php://memory', 'w+');
var_dump(curl_setopt($ch, CURLOPT_FILE, $out));
var_dump(curl_exec($ch), curl_errno($ch));
rewind($out);
var_dump(stream_get_contents($out));
$copy = $file . '.copy';
$in = fopen($file, 'r');
$up = curl_init(file_url($copy));
var_dump(curl_setopt($up, CURLOPT_UPLOAD, true), curl_setopt($up, CURLOPT_INFILE, $in));
var_dump(curl_exec($up), file_get_contents($copy));
var_dump(curl_setopt($ch, CURLOPT_POSTFIELDS, ['f' => new CURLFile($file), 'g' => new CURLFile('no such file')]));
$clone = curl_copy_handle($ch);
var_dump($clone instanceof CurlHandle);
unset($ch, $clone, $up);
fclose($in);
unlink($file);
unlink($copy);
echo "done\n";
