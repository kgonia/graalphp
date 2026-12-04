<?php
namespace N;
#[Override]
function userOverride() {}
function g(
    $a,
    #[\SensitiveParameter]
    #[\Override]
    $b
) {}
