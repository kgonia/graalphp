# 114: An exception's trace doesn't keep its frames' arguments alive, so their destructors run early (B1 and Truffle PHP)

**State:** Open (found 2026-12-02 in the W3-3b Round 2 sign-off fix, while writing the P2-A regression test)

**Symptom:** under PHP's default `zend.exception_ignore_args=0` (the docker oracle has no php.ini, so the default),
an exception's trace holds a copy of each frame's arguments, by-reference ones included. An object that only the
trace still holds is freed when the exception is, not before. B1 runs its destructor earlier, when its last
variable lets go. D17 (`wiki/decisions.md`) requires php-src's lifetimes: a destructor that runs early is a bug.

Repro: a builtin's argument destructor throws while a by-reference argument still holds an object, and the
builtin then overwrites that argument.
```php
class A { public $s; function __construct($s) { $this->s = $s; }
          function __destruct() { echo "A({$this->s})::destruct\n"; } }
class D { function __toString(): string { return "a"; }
          function __destruct() { throw new Exception("d"); } }
function f() { $c = new A("old"); try { str_replace(new D, "b", "aa", $c); } finally { echo "left\n"; } }
try { f(); } catch (Exception $e) { echo "caught\n"; }
echo "after\n"; unset($e); echo "end\n";
```
PHP 8.5.13: `left`, `caught`, `after`, `A(old)::destruct`, `end`. The trace's `str_replace` frame holds `$c`'s old
value until `$e` goes. B1: `A(old)::destruct` comes first, inside `str_replace`, when the count is written to `$c`.
With `-d zend.exception_ignore_args=1` (php.ini-production's value) PHP matches B1.

The same holds for any object an argument holds, including the throwing argument itself. PHP's trace takes
`new D` from the `str_replace` frame before the argument's conversion releases it, so an object in one of its
properties also lives until the exception goes.

**Cause (B1, not yet traced in detail):** `B1Exception` can put `args` in a trace row, but the repro shows that a
builtin call's arguments are not kept alive by the trace. B1 also doesn't model the `zend.exception_ignore_args`
setting: `ini_get` and `ini_set` of it stop as unsupported (`B1RequestContext.iniValue`). The Truffle side's cause
hasn't been looked at.

**Truffle PHP:** the same. On the repro above, `./bin-php.sh` (Truffle, JVM mode) and B1 (`B1Main`, extended)
both print `A(old)::destruct` first, which is PHP's `exception_ignore_args=1` order (checked 2026-12-02 on the
W3-3b tree).

**Where it showed up:** the P2-A regression case (a destructor that runs under a builtin's pending throw keeps
the output handler) could not be a `w3_3b_*` fixture, because those compare with the oracle's default settings.
It is `W3ExtensionsTest.aDestructorUnderAPendingBuiltinThrowKeepsTheOutputHandler`, whose expected text is PHP's
with `zend.exception_ignore_args=1`. Fixing this issue should add the default-setting case as a fixture.

**Fix (outline):** a trace row takes counted copies of its frame's arguments (by-reference ones dereferenced), as
`zend_fetch_debug_backtrace` does with `DEBUG_BACKTRACE_PROVIDE_OBJECT` off and `exception_ignore_args` off. The
rows are released when the exception is. Model `zend.exception_ignore_args`: default 0, `ini_set` honoured.
