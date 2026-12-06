<?php
// Writes php-core/src/main/resources/pl/codeloom/php/core/php-classes.txt: the reference php-cli's built-in classes,
// interfaces and traits (lower case, sorted), which B1's unserialize() declines rather than make incomplete
// objects of when B1 doesn't define them. Run it on the reference PHP 8.5.13 image:
//   docker run --rm -v "$PWD:/w" -w /w php:8.5-cli php tools/php-classes.php > php-core/src/main/resources/pl/codeloom/php/core/php-classes.txt
$names = array_map('strtolower', array_merge(get_declared_classes(), get_declared_interfaces(), get_declared_traits()));
$names = array_unique($names);
sort($names);
echo implode("\n", $names), "\n";
