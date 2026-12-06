<?php
$depth = ($depth ?? 0) + 1;
if ($depth < 3) include __DIR__ . '/nested.php';
return $depth;
