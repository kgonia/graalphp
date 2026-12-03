<?php
function first() {}
function declare_twice() {
    function first() {}
}
echo "before\n";
declare_twice();
echo "not reached\n";
