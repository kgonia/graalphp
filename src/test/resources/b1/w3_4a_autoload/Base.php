<?php
echo "loading Base\n";
abstract class Base implements Shape { use Named; const KIND = 'base'; public static $made = 0; }
