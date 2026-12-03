<?php
var_dump((new ErrorException())->getMessage());
try { new ErrorException('a','b'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { new ErrorException([],1); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { new ErrorException('a',1,[]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { new ErrorException('a',1,1,[]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { new ErrorException('a',1,1,null,[]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { new ErrorException('a',1,1,null,1,1); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
$e = new ErrorException('m',2,3,'custom.php',42); echo $e->getMessage(), ':', $e->getCode(), ':', $e->getSeverity(), ':', $e->getFile(), ':', $e->getLine(), "\n";
try { exit([]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
var_dump(new ErrorException);
