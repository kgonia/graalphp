<?php
ob_start(function ($b) { exit(32); }); echo "discarded\n";
