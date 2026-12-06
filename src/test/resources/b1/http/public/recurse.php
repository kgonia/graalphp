<?php
// unbounded recursion: B1 runs out of Java stack (a StackOverflowError inside the server)
function down($n) { return $n === -1 ? 0 : down($n + 1); }
echo down(0);
