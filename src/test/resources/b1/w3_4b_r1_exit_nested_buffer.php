<?php
ob_start(fn($x) => 'outer');
ob_start(function ($x) { exit(28); }); echo 'inner';
