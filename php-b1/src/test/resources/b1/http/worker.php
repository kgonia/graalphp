<?php
// A generic worker for B1HttpMain --mode=worker: it boots nothing and runs the script each request names.
return function () {
    require $_SERVER['SCRIPT_FILENAME'];
};
