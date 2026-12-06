<?php
// holds its worker for a second
$t = microtime(true);
while (microtime(true) - $t < 1.0) {
}
echo "slow\n";
