<?php
ob_start(function ($s) { throw new RuntimeException('ob boom'); });
echo 'hi';
