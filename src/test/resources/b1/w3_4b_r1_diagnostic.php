<?php
class D { function __construct(public $n) {} }
set_error_handler(function ($no,$str) { throw new ErrorException($str); });
$o = new D('holder'); try { $o->dyn=1; } catch (ErrorException $e) {} var_dump(isset($o->dyn));
$arr=[1]; try { $arr[]=$undef; } catch (ErrorException $e) {} var_dump(count($arr));
try { $o->n=$undef2; } catch (ErrorException $e) {} var_dump($o->n);
try { $copy=$undef3; } catch (ErrorException $e) {} var_dump(array_key_exists('copy',$GLOBALS));
restore_error_handler();
