<?php
spl_autoload_register(function ($cls) {
    echo "autoload($cls)\n";
    $files = ['Base' => 1, 'Shape' => 1, 'Named' => 1, 'Circle' => 1, 'Util' => 1, 'Ser' => 1];
    if (isset($files[$cls])) require __DIR__ . "/w3_4a_autoload/$cls.php";
});
var_dump(class_exists('Nope'), class_exists('Nope2', false));
$c = new Circle(2);
echo $c->name(), " ", $c->area(), " ", Circle::KIND, " ", Base::$made, "\n";
echo Util::VERSION, " ", Util::hi(), " ", Util::$count, "\n";
var_dump(class_exists('Util'), interface_exists('Shape'), trait_exists('Named'));
$o = unserialize('O:3:"Ser":1:{s:1:"x";i:5;}');
echo $o->x, "\n";
$u = unserialize('O:7:"Missing":1:{s:1:"a";i:1;}');
var_dump($u);
var_dump($c instanceof Missing2);
try { new Missing3; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { Missing4::foo(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { echo Missing5::X; } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(is_a('Circle', 'Shape', true), is_subclass_of('Nope6', 'Shape'));
spl_autoload_register(function ($cls) { echo "second($cls)\n"; }, true, true);
var_dump(class_exists('Nope7'));
var_dump(count(spl_autoload_functions()));
try { $f = function () { throw new Exception("from loader"); }; spl_autoload_register($f); class_exists('Nope8'); } catch (Exception $e) { echo $e->getMessage(), "\n"; }
spl_autoload_unregister($f);
function make($n) { return new $n; }
try { make('Nope9'); } catch (Error $e) { echo $e->getMessage(), "\n"; }
echo "end\n";
