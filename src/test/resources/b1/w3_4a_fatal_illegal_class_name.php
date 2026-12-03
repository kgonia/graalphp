<?php
// a class reference that is a non-string literal is a compile-time fatal: nothing runs
echo "never\n";
echo (2)::class;
