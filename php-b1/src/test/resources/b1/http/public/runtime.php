<?php
// Runtime fixes of W5-1 R1, as php -S answers them: a user wrapper's stream_set_option() result is freed at once
// (P0-1); a read that throws leaves stream_close() out (P1-6); stream_get_wrappers() lists the user wrapper (P1-5);
// a Stringable path is converted once (P1-6); ob_get_status()'s buffer_size (P1-4); Random's objects can't be
// cloned or serialized (P1-7). Guarded, so a persistent worker runs it again.
if (!class_exists('R1Token')) {
    class R1Token {
        public function __destruct() { echo "token destructed\n"; }
    }
    class R1Wrapper {
        public $context;
        private $path = '';
        private $pos = 0;
        public function __destruct() { echo "wrapper destructed\n"; }
        public function stream_open($path, $mode, $options, &$opened_path) { $this->path = $path; return true; }
        public function stream_set_option($option, $arg1, $arg2) { return new R1Token(); }
        public function stream_read($count) {
            if (str_contains($this->path, 'boom')) throw new RuntimeException('read boom');
            $data = '<?php return 123;';
            $chunk = substr($data, $this->pos, $count);
            $this->pos += strlen($chunk);
            return $chunk;
        }
        public function stream_eof() { return $this->pos >= 17; }
        public function stream_stat() { return ['size' => 17]; }
        public function stream_close() { echo "closed\n"; }
    }
    class R1Path {
        public $calls = 0;
        public function __toString(): string { $this->calls++; return __DIR__ . '/static.txt'; }
    }
}
if (!in_array('r1w', stream_get_wrappers(), true)) stream_wrapper_register('r1w', R1Wrapper::class);
echo in_array('r1w', stream_get_wrappers(), true) ? "listed\n" : "missing\n";
$result = include 'r1w://ok';
echo "include $result\n";
try {
    include 'r1w://boom';
} catch (RuntimeException $e) {
    echo 'caught ', $e->getMessage(), "\n";
}
$path = new R1Path();
echo file_get_contents($path);
echo "toString calls $path->calls\n";
foreach ([0, 1, 2, 4095, 4096, 4097, 8192] as $size) {
    ob_start(null, $size);
    $status = ob_get_status(false);
    ob_end_clean();
    echo $size, ' => ', $status['buffer_size'], "\n";
}
foreach ([new \Random\Engine\Secure(), new \Random\Randomizer()] as $object) {
    try {
        $copy = clone $object;
        echo "cloned\n";
    } catch (Error $e) {
        echo get_class($e), ': ', $e->getMessage(), "\n";
    }
    try {
        echo serialize($object), "\n";
    } catch (Exception $e) {
        echo get_class($e), ': ', $e->getMessage(), "\n";
    }
}
