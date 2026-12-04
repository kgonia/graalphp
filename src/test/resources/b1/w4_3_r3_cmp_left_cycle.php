<?php
$a=[&$a]; $b=[[[1]]]; $c=[[1,2]];
try { var_dump($a <=> $b); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
try { var_dump($b <=> $a); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
try { var_dump($a <=> $c); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
try { var_dump($c <=> $a); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
try { var_dump($a == $b); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
try { var_dump($a < $c); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
$cyc=[1,&$cyc];
try { var_dump($cyc <=> [1,[1,[1,[1,2]]]]); } catch (Throwable $e) { echo get_class($e)," ",$e->getMessage(),"\n"; }
