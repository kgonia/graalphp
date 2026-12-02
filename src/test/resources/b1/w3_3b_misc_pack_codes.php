<?php
// pack()'s "unknown format code" ValueError is a C string made with "%c": a NUL code ends the message at
// "Type ", and a code past ASCII is its own byte, not that byte's UTF-8 encoding (shown in hex).
foreach (["\0", "\xE9", "\x80Z", "c\0q", "a*\xFF", "k", "\x7F"] as $format) {
    try {
        pack($format, 1, 2);
    } catch (ValueError $e) {
        echo bin2hex($e->getMessage()), " ", strlen($e->getMessage()), "\n";
    }
}
