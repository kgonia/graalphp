<?php
// W3-3b: what ext/curl's handles keep alive, counted as php-src counts it (zend_fcc_addref for a callback, a zval
// copy for CURLOPT_PRIVATE and the multi handle's easy handles) and given up on replacement, curl_reset(), the
// handle's free or the cycle collector; a destructor that throws meanwhile. Network-free.
class Writer {
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function write($ch, $data) { return strlen($data); }
    public function __destruct() { echo "[", $this->name, " destructed]\n"; }
}
class Tagged {
    public $tag;
    public function __construct($tag) { $this->tag = $tag; }
    public function __destruct() { echo "[", $this->tag, " gone]\n"; }
}
class Thrower {
    public $what;
    public function __construct($what) { $this->what = $what; }
    public function progress($ch, $a, $b, $c, $d) { return 0; }
    public function __destruct() { echo "[", $this->what, " throws]\n"; throw new Exception($this->what); }
}
class Pusher {
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function push($parent, $pushed, $headers) { return CURL_PUSH_DENY; }
    public function __destruct() { echo "[", $this->name, " destructed]\n"; }
}

echo "-- callbacks\n";
$ch = curl_init();
$w = new Writer('first');
curl_setopt($ch, CURLOPT_WRITEFUNCTION, [$w, 'write']);
unset($w);
echo "unset first\n";
curl_setopt($ch, CURLOPT_WRITEFUNCTION, [new Writer('second'), 'write']);
echo "replaced by second\n";
curl_setopt($ch, CURLOPT_WRITEFUNCTION, null);
echo "cleared\n";
curl_setopt($ch, CURLOPT_WRITEFUNCTION, [new Writer('rejected'), 'write']);
try {
    curl_setopt($ch, CURLOPT_WRITEFUNCTION, 'no_such_function');
} catch (TypeError $e) {
    echo "TypeError\n";
}
// the exception's trace holds the call's arguments (the handle) until it goes
unset($e);
echo "after the TypeError\n";
curl_setopt($ch, CURLOPT_HEADERFUNCTION, [new Writer('header'), 'write']);
curl_setopt($ch, CURLOPT_PROGRESSFUNCTION, [new Writer('progress'), 'write']);
$copy = curl_copy_handle($ch);
var_dump($copy instanceof CurlHandle);
curl_reset($ch);
echo "original reset\n";
unset($copy);
echo "copy freed\n";

echo "-- private\n";
curl_setopt($ch, CURLOPT_PRIVATE, new Tagged('private one'));
var_dump(curl_getinfo($ch, CURLINFO_PRIVATE)->tag);
curl_setopt($ch, CURLOPT_PRIVATE, 'plain');
echo "private replaced\n";
var_dump(curl_getinfo($ch, CURLINFO_PRIVATE));
curl_setopt($ch, CURLOPT_PRIVATE, new Tagged('private two'));
curl_reset($ch);
echo "reset keeps private\n";
var_dump(curl_getinfo($ch, CURLINFO_PRIVATE)->tag);
unset($ch);
echo "handle freed\n";

echo "-- cycles\n";
$other = curl_init();
curl_setopt($other, CURLOPT_WRITEFUNCTION, [new Writer('other'), 'write']);
curl_setopt($other, CURLOPT_PRIVATE, $other);
unset($other);
echo "cycle left\n";
var_dump(gc_collect_cycles() > 0);
echo "cycle collected\n";
$closure = function ($ch, $data) use (&$closure) { return strlen($data); };
$cc = curl_init();
curl_setopt($cc, CURLOPT_WRITEFUNCTION, $closure);
curl_setopt($cc, CURLOPT_PRIVATE, new Tagged('closure handle'));
unset($closure, $cc);
echo "closure handle left\n";
gc_collect_cycles();
echo "closure handle collected\n";
$captured = curl_init();
curl_setopt($captured, CURLOPT_PRIVATE, new Tagged('captured handle'));
$callback = function ($ch, $data) use ($captured) { return strlen($data); };
curl_setopt($captured, CURLOPT_HEADERFUNCTION, $callback);
unset($captured, $callback);
echo "captured handle left\n";
var_dump(gc_collect_cycles() >= 2);
echo "captured handle collected\n";

echo "-- destructors that throw\n";
$t = curl_init();
curl_setopt($t, CURLOPT_PROGRESSFUNCTION, [new Thrower('replaced'), 'progress']);
try {
    curl_setopt($t, CURLOPT_PROGRESSFUNCTION, null);
    echo "not reached\n";
} catch (Exception $e) {
    echo "caught ", $e->getMessage(), "\n";
}
unset($e);
curl_setopt($t, CURLOPT_PROGRESSFUNCTION, [new Thrower('reset'), 'progress']);
try {
    curl_reset($t);
    echo "not reached\n";
} catch (Exception $e) {
    echo "caught ", $e->getMessage(), "\n";
}
unset($e);
curl_setopt($t, CURLOPT_PRIVATE, new Thrower('freed'));
try {
    unset($t);
    echo "not reached\n";
} catch (Exception $e) {
    echo "caught ", $e->getMessage(), "\n";
}
unset($e);
echo "after the throws\n";

echo "-- multi\n";
$mh = curl_multi_init();
$easy = curl_init();
curl_setopt($easy, CURLOPT_PRIVATE, new Tagged('easy in multi'));
curl_multi_add_handle($mh, $easy);
unset($easy);
echo "easy kept by the multi handle\n";
curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, [new Pusher('push one'), 'push']);
curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, [new Pusher('push two'), 'push']);
echo "push replaced\n";
curl_multi_close($mh);
echo "multi closed\n";
unset($mh);
echo "multi freed\n";
$mh = curl_multi_init();
$easy = curl_init();
curl_setopt($easy, CURLOPT_PRIVATE, new Tagged('removed easy'));
curl_multi_add_handle($mh, $easy);
curl_multi_remove_handle($mh, $easy);
unset($easy);
echo "removed easy freed\n";
$easy = curl_init();
curl_setopt($easy, CURLOPT_PRIVATE, new Tagged('easy of freed multi'));
curl_multi_add_handle($mh, $easy);
unset($easy);
curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, [new Pusher('push three'), 'push']);
unset($mh);
echo "second multi freed\n";

echo "-- share\n";
$sh = curl_share_init();
$user = curl_init();
curl_setopt($user, CURLOPT_SHARE, $sh);
curl_setopt($user, CURLOPT_PRIVATE, new Tagged('share user'));
unset($sh);
echo "share kept\n";
unset($user);
echo "done\n";
