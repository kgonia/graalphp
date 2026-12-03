<?php
// exit unwinds without running catch or finally blocks; destructors and shutdown functions still run.
class Res {
    public function __construct(public $name) { echo "open {$this->name}\n"; }
    public function __destruct() { echo "close {$this->name}\n"; }
}
register_shutdown_function(function ($tag) { echo "shutdown 1 ($tag)\n"; }, 'arg');
register_shutdown_function('second_shutdown');
function second_shutdown() {
    echo "shutdown 2\n";
    register_shutdown_function(function () { echo "shutdown 3, registered during shutdown\n"; });
}
$global = new Res('global');

function work() {
    $local = new Res('local');
    try {
        try {
            echo "about to exit\n";
            exit("exit message\n");
        } catch (Throwable $t) {
            echo "never caught\n";
        } finally {
            echo "finally does not run\n";
        }
    } finally {
        echo "outer finally does not run\n";
    }
    echo "not reached\n";
}
$f = fn() => work();
array_map($f, [1]);
echo "not reached either\n";
