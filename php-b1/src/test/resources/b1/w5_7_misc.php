<?php
$f = tempnam(sys_get_temp_dir(), 'w57');
var_dump(error_log("one", 3, $f), error_log("two\n", 3, $f), file_get_contents($f));
try { error_log("x", 2); } catch (ValueError $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
ini_set('error_log', $f);
var_dump(error_log("logged"));
var_dump(preg_replace('/^\[[^\]]+\] /m', '[T] ', file_get_contents($f)));
unlink($f);
var_dump(sleep(0), usleep(1000));
try { sleep(-1); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { usleep(-1); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
$c = get_defined_constants(true);
var_dump($c['session'], $c['zlib']['ZLIB_ENCODING_DEFLATE'], $c['openssl']['OPENSSL_RAW_DATA'], isset($c['user']));
var_dump(array_slice(array_keys($c), 0, 3));
define('W57_A', [1, 'x']);
const W57_B = 2.5;
$c = get_defined_constants(true);
var_dump($c['user']);
$flat = get_defined_constants();
var_dump(array_slice($flat, -2), $flat['E_ALL'], $flat['PHP_EOL'], $flat['PHP_INT_MAX'], $flat['M_PI']);
$ext = get_loaded_extensions();
var_dump(in_array('session', $ext), in_array('zlib', $ext), in_array('openssl', $ext), in_array('Core', $ext));
var_dump(extension_loaded('session'), extension_loaded('zlib'), extension_loaded('openssl'));
var_dump(function_exists('session_start'), function_exists('gzcompress'), function_exists('openssl_encrypt'));
var_dump(ini_get('session.name'), ini_get('zlib.output_compression'), ini_get('session.upload_progress.enabled'));
var_dump(ini_set('openssl.cafile', '/x'), ini_set('session.gc_divisor', '0'), ini_set('session.cookie_lifetime', '-1'));
var_dump(ini_set('session.name', '123'), ini_set('session.name', 'a.b'), ini_set('session.name', 'OK'), session_name());
