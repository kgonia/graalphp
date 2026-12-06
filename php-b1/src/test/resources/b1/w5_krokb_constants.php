<?php
// Krok B: user constants beside the engine's (WordPress's MB_IN_BYTES; gd not loaded: IMG_AVIF is the script's), engine constants B1 folds
define('MB_IN_BYTES', 1024 * 1024);
var_dump(MB_IN_BYTES, defined('MB_IN_BYTES'));
var_dump(IMAGETYPE_AVIF, IMAGETYPE_WEBP, PHP_OUTPUT_HANDLER_STDFLAGS, PHP_OUTPUT_HANDLER_CLEANABLE, INFO_MODULES, CREDITS_ALL);
var_dump(defined('IMG_AVIF'), defined('\IMAGETYPE_AVIF'));
define('IMG_AVIF', 32);
var_dump(IMG_AVIF, constant('IMG_AVIF'));
try { var_dump(NOT_DEFINED_ANYWHERE); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
try { var_dump(constant('ALSO_NOT_DEFINED')); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
var_dump(define('IMAGETYPE_AVIF', 1));
