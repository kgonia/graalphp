<?php
set_error_handler(function ($no, $message) { echo str_replace('(' . getcwd() . ')', '(<cwd>)', $message), "\n"; return true; });
var_dump(include_once '');
try { require_once ''; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
restore_error_handler();
