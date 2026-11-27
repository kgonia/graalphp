# B1 coverage dashboard (W3-1 baseline, 2026-11-27)

Milestone B1 stage **W3-1** ([b1-plan.md §6.2](b1-plan.md#62-ordered-execution-plan-for-weeks-3-do-the-5-force-multipliers-first)):
where B1 stands on real code, ranked so every later stage (W3-2..W4+) burns down the largest blocker first. Two tools,
both Truffle-free and run on stock Temurin OpenJDK 25.0.4 (`-XX:-UseJVMCICompiler`, 0 Truffle classes loaded):

- **`B1CoverageScanMain`**: lowers every WordPress file and every runnable `.phpt` case with
  `PhpIrLowerer.lowerB1File`, compiles each lowered unit (`B1Compiler.compileB1` into a throwaway context: hidden
  classes defined and JVM-verified, nothing executed), ranks the first `UnsupportedIr` of each declined unit by
  `UnsupportedIr.category()`, and ranks the builtins the code calls that `B1RequestContext` does not register.
  The full report is [below](#scan-report); a rerun on the same trees is byte-identical, in any JVM (checked in
  separate JVMs with CDS on and off, every category and builtin listed).
- **`B1BatchMain --extended`**: runs the `.phpt` cases at the B1 language level against PHP 8.5.13's oracle output.

## Reproduce

```sh
# Truffle-free classes as tools/verify-b1-standalone.ps1 builds them (target/b1-standalone/<id>/classes).
java -Xmx512m -XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler -cp <classes> \
    pl.codeloom.php.b1.B1CoverageScanMain --wordpress=target/gate2/wordpress --phpt=target/phpt --out=<report.md>
# Linux Docker; the repo must be mounted at /w: tests/phpt/oracle.sh's expected output embeds /w/... paths.
docker run --rm --cpuset-cpus=14-21 -v <repo>:/w -w /w \
    eclipse-temurin@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 \
    java -Xmx1g -XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler -cp <classes> pl.codeloom.php.b1.B1BatchMain \
    target/phpt --extended --jobs=8 --all
```

The scan takes 15 s for both corpora (heap peak 309 MB under `-Xmx512m`). `B1BatchMain` options: `--extended`
(lower with `lowerB1File`, compile with `compileB1` so evals and includes stay at the B1 level, count a construct the
runtime declines, `B1RequestContext.Unsupported`, as `unsupported`), `--jobs=N` (output stays in manifest order),
`--all`, and `--no-precheck` (see below).

## Headline numbers

| | WordPress (`target/gate2/wordpress`) | `.phpt` (`target/phpt`) |
|---|---:|---:|
| units | 2,084 files | 7,341 runnable cases (7,458 in the manifest, 117 SKIPIF) |
| `lowerFile` lowered (Truffle-level subset) | 109 (5.2%) | 634 (8.6%) |
| **`lowerB1File` lowered (B1 level)** | **986 (47.3%)** | **2,582 (35.2%)** |
| ... and `compileB1` clean | 985 | 2,580 |
| ... and no call to a missing builtin | 696 (33.4%) | 992 (13.5%) |
| `UnsupportedIr` / `PhpCompileFatal` / `ZendCompileError` / other | 1,098 / 0 / 0 / 0 | 4,579 / 37 / 143 / 0 |
| distinct first-blocker categories | 53 | 188 |
| distinct missing builtins (all units / lowered units) | 559 / 92 | 429 / 335 |

## `B1BatchMain` baselines (Linux Docker, stock Temurin 25.0.4, `--cpuset-cpus=14-21`)

| mode | cases | jobs | pass | unsupported | diff | error | timeout | wall |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| default | `Zend/tests/{gc,exceptions,generators,fibers}` | 1 | **142** | 261 | **0** | **0** | **0** | 233 s |
| default, `--no-precheck` | same | 8 | 142 | 261 | 0 | 0 | 0 | 32 s |
| `--extended` | same | 8 | 161 | 199 | 43 | 0 | 0 | 28 s |
| `--extended --no-precheck` | same | 8 | 161 | 199 | 43 | 0 | 0 | 40 s |
| **`--extended`** | **all 5 suites (7,341)** | 8 | **977** | 4,645 | 1,699 | 20 | 0 | 336 s |
| `--extended --no-precheck` | all 5 suites | 8 | 977 | 4,645 | 1,699 | 20 | 0 | 596 s |
| default | all 5 suites | 8 | 708 | 6,532 | 89 | 12 | 0 | 94 s |

`--extended` per suite:

| suite | pass | unsupported | diff | error | timeout |
|---|---:|---:|---:|---:|---:|
| `Zend/tests` | 754 | 3,787 | 406 | 16 | 0 |
| `ext/standard/tests` | 124 | 618 | 1,145 | 4 | 0 |
| `ext/pcre/tests` | 3 | 56 | 86 | 0 | 0 |
| `ext/json/tests` | 0 | 51 | 27 | 0 | 0 |
| `tests/lang` | 96 | 133 | 35 | 0 | 0 |

How to read it:

- Default mode is the Week 2 baseline unchanged: 142/142 supported cases pass with 0 diff, 0 error, 0 timeout.
  `--extended` keeps all 142 (case by case: 142 pass→pass, 19 unsupported→pass, 43 unsupported→diff,
  199 unsupported→unsupported). Over all 7,341 cases it changes no outcome of a case default mode runs
  (708 pass→pass, 89 diff→diff, 12 error→error) and moves 1,887 unsupported cases: 269 to pass, 1,610 to diff,
  8 to error.
- **`unsupported`**: the lowering declines the case (`UnsupportedIr`), or the runtime declines a construct it does
  not model (`B1RequestContext.Unsupported`, `--extended` only; default mode keeps counting that as `error`).
- **`diff`** at the B1 level includes calls to builtins B1 lacks: `lowerB1File` resolves unknown functions at run
  time, so PHP's `Call to undefined function` ends the case with exit 255 where PHP exits 0. The scan's
  "no call to a missing builtin" row (992 cases) bounds what can pass before W3-3.
- **`error`**: the child JVM died of an internal B1 exception (below).
- **Pre-check**: a case whose lowering throws `UnsupportedIr` in the batch process is `unsupported` without a child
  JVM (the child would lower the same bytes under the same name first and exit 77 before running PHP). Everything
  else, `PhpCompileFatal`, `ZendCompileError` and `StackOverflowError` included, runs in its own child. The
  per-case output with the pre-check is byte-identical to `--no-precheck` (every case isolated) in both modes on
  the four directories and, with `--extended`, on all 7,341 cases.

## Findings to schedule (not diagnosed in W3-1)

1. **20 internal errors under `--extended`** (the child died of a Java exception). 12 of them fail the same way in
   default mode, outside the four directories Week 2 measured (`Zend/tests/{bug75921,methods-on-non-objects}.php`,
   `closures/{bug78658,closure_013,closure_022,closure_057,closure_bindTo_preserves_used_variables,closure_invoke_case_insensitive}.php`,
   `variadic/closure_invoke.php`, `varSyntax/tempPropFetchByRefError.php`,
   `ext/standard/tests/array/array_next_error{1,2}.php`); 8 are new because `--extended` lowers them. Default mode
   also has 89 diffs there.
   Exceptions, from the run's stderr: 10 × `ClassCastException: B1Closure cannot be cast to B1Object`,
   2 × `ClassCastException: B1Array cannot be cast to B1Ref` (in `B1RequestContext$Builtin.invoke1`), 2 × B1-09
   (finding 2), 2 × `NullPointerException` (from `runScript`), and one each of an NPE in `B1RequestContext.resolve`
   (`definition()` of null), `B1Bytes` → `B1Object`, `B1Array` → `B1Object`, and `B1Array` → `B1Object` in
   `B1Object.destruct` at shutdown. Cases: `Zend/tests/{bug75921,bug78531,gh17162,methods-on-non-objects}.php`,
   `Zend/tests/closures/{bug78658,closure_013,closure_022,closure_036,closure_045,closure_057,closure_062,closure_bindTo_preserves_used_variables,closure_invoke_case_insensitive}.php`,
   `Zend/tests/variadic/closure_invoke.php`, `Zend/tests/varSyntax/{magic_const_deref,tempPropFetchByRefError}.php`,
   `ext/standard/tests/array/{array_next_error1,array_next_error2,max_variation1,min_variation1}.php`. The children
   ran concurrently, so stderr does not pair each exception with its case.
2. **B1-09 constant pool overflow on large literal arrays** (lowered, emitted, rejected by `B1Lint` before
   definition): `wp-includes/assets/icon-library-manifest.php` (2,994 > 2,000 entries) and
   `ext/standard/tests/array/{max,min}_variation1.php` (3,963). The only `compileB1` failures in either corpus.
3. **WordPress Pareto** (first blockers over 1,098 unsupported files): `AST_NAMESPACE` 301 (27.4%),
   `AST_CLASS(extends)` 227 (20.7%), superglobals 169 (15.4%: `$_GET` 56, `$_REQUEST` 41, `$GLOBALS` 32,
   `$_SERVER` 21, `$_POST` 15, `$_COOKIE` 2, `$_FILES` 2), `AST_CONST(engine constant)` 65 (5.9%), `AST_USE` 43,
   `AST_FUNC_DECL(nested)` 36 (`if (!function_exists(...)) { function ... }`), `AST_NAME(type)` 34 (class-typed
   parameters), `AST_CLASS(abstract)` 29, `AST_CLASS_CONST_GROUP` 28. Namespaces, `extends` and superglobals alone
   are 63.5% of the declined files: W3-4's OOP backbone and request-lifecycle core.
4. **`.phpt` Pareto** (over 4,579): `AST_CONST(engine constant)` 552 (12.1%: `E_*`, `PHP_*`, `SORT_*`, ...),
   `AST_CLASS(extends)` 279, `AST_CLASS(trait)` 225, `AST_CLASS(interface)` 223, `AST_NAMESPACE` 221,
   `AST_PROP_ELEM(hooks)` 137, `AST_CLASS(enum)` 133, `AST_UNARY_OP(@)` 125, `AST_PRINT` 116, `AST_NAME(type)` 112.
5. **Missing builtins.** WordPress, by files calling it: `in_array` 328, `printf` 254, `substr` 202,
   `array_merge` 200, `explode` 194, `preg_match` 187, `function_exists` 184, `exit` 177, `class_exists` 173,
   `preg_replace` 152; in the 986 files that already lower: `printf` 113, `in_array` 43, `function_exists` 36,
   `exit` 31, `basename` 24, `array_merge` 20. `.phpt`: `printf` 224, `set_error_handler` 182, `unserialize` 173,
   `fopen` 164, `print_r` 132, `error_reporting` 124, `serialize` 122, `fclose` 109, `get_class` 94
   (frame-sensitive, declined as `AST_CALL(get_class)`), `spl_autoload_register` 89. PHP 8.5 parses `exit`/`die`
   and `clone` as function calls, so both show up here (`exit` 177 WordPress files, `clone` 60).

## Category scheme

`UnsupportedIr.category()` is the php-ast kind plus the declined form, with no identifiers, literals or lines, so
it aggregates across files; `getMessage()` keeps its `KIND@line` start and adds the form and, where useful, the
name involved (`AST_CONST@142 (engine constant): JSON_HEX_TAG`). Forms come from the node's flags for
operator-like kinds (`AST_BINARY_OP(**)`, `AST_UNARY_OP(@)`, `AST_CAST(object)`, `AST_TYPE(bool)`,
`AST_MAGIC_CONST(__NAMESPACE__)`, `AST_CLASS(trait)`) and from the check that failed elsewhere
(`AST_CLASS(extends)`, `AST_ASSIGN(destructuring)`, `AST_FUNC_DECL(nested)`, `AST_CONST(default value)`,
`AST_CALL(compact)` for frame-sensitive builtins, `AST_NAME(parent)`). Whole-unit reasons are
`compile diagnostics(E_DEPRECATED)` (with the first diagnostic in the message), `special variable $_SERVER`,
`jump into protected region` and `invalid loop transfer`. The categorization only splits existing checks; what
`lowerFile` and `lowerB1File` accept is unchanged (189/189 Maven tests, the 142/142 default batch above). A
category's sample message does not depend on the JVM run: the `implements signature` check walks each interface's
methods in declaration order (`ArrayAccess::offsetExists`), not in `Map.of`'s per-process salted order.

`compile_fatal` is PHP's compile-time fatal error, raised by `lowerB1File` (the lowerer's checks) or by
`compileB1` while it declares the unit's functions and classes (`Cannot redeclare function strlen()`, which PHP
also raises before running the file); neither corpus has a case of the second kind today. `compileB1` failures
listed under "Internal errors" are only the B1 compiler's own (B1-09 below).

Missing builtins are direct calls by name, resolved the way PHP resolves them at the call (the parser's `Names`: the
namespace and the `use` imports in effect, grouped ones included). A fully qualified or plain global call names that
global function; an unqualified call in a namespace names the namespace's function if the corpus declares one, else
the global function PHP falls back to; a qualified or `namespace\` call names a namespaced function, which is never
a builtin. Declarations count under their namespace (sodium_compat's `namespace Sodium; function bin2hex()` is
`Sodium\bin2hex`, so it no longer hides PHP's `bin2hex()`: 6 WordPress files, 12 call sites, and `hex2bin()` 1 file,
5 sites, now listed; in `.phpt` 6 functions that `use function` imports or namespaces resolve to the case's own
declarations are no longer listed, and `bar()` and `test2()` count fewer cases). The builtins excluded are those `B1RequestContext.registeredBuiltins()` reports
(40, read from the function table the constructor fills), the calls `PhpIrLowerer.loweredCall` covers
(`func_get_args`, `call_user_func`, `call_user_func_array`) and functions declared in the corpus (WordPress: any
file; a case: itself or a file it includes by a literal path). Calls to namespaced functions the corpus does not
declare, dynamic calls and string callbacks are not counted.

## Scan report

*Generated by `B1CoverageScanMain` (command above); headings shifted one level down.*

Generated by `pl.codeloom.php.b1.B1CoverageScanMain`. Each unit is lowered with `PhpIrLowerer.lowerB1File` (the B1 language level); a lowered unit is compiled with `B1Compiler.compileB1` into a throwaway context (hidden classes defined and verified, nothing executed). A PHP compile-time fatal error is `compile_fatal` whether `lowerB1File` raises it or `compileB1` does while declaring the unit's functions and classes (`Cannot redeclare function strlen()`). `lowerFile` (the Truffle-level subset) is counted for comparison.

Missing builtins: direct calls by name in the parse tree of every parsed unit (declined units included), resolved as PHP resolves them (the namespace and `use function` imports in effect; an unqualified call in a namespace reaches that namespace's function if the corpus declares one, else the global one), excluding the 40 builtins `B1RequestContext` registers, the calls the lowerer lowers itself (`func_get_args`, `call_user_func`, `call_user_func_array`) and functions declared by the corpus (WordPress: any file; a `.phpt` case: the case or a file it includes by a literal path). Calls to namespaced functions the corpus does not declare, dynamic calls and string callbacks are not counted.

### WordPress (`target/gate2/wordpress`)

| files | count | share |
|---|---:|---:|
| files | 2084 | |
| `lowerB1File` lowered | 986 | 47.3% |
| `lowerB1File` unsupported | 1098 | 52.7% |
| `lowerB1File` compile_fatal | 0 | 0.0% |
| `lowerB1File` parse_error | 0 | 0.0% |
| `lowerB1File` other_error | 0 | 0.0% |
| `lowerFile` lowered (Truffle-level subset) | 109 | 5.2% |
| lowered and `compileB1` clean | 985 | 47.3% |
| lowered, compiled, no missing builtin call | 696 | 33.4% |

#### By directory

| directory | files | lowered | unsupported | compile_fatal | parse_error | other_error |
|---|---:|---:|---:|---:|---:|---:|
| `(root)` | 17 | 3 | 14 | 0 | 0 | 0 |
| `wp-admin/` | 243 | 63 | 180 | 0 | 0 | 0 |
| `wp-content/` | 645 | 591 | 54 | 0 | 0 | 0 |
| `wp-includes/` | 1179 | 329 | 850 | 0 | 0 | 0 |

#### Top 20 first-blocker `UnsupportedIr` categories

53 categories over 1098 unsupported files; sorted by files descending, then category. A unit counts once, under the first construct the lowerer declines.

| # | category | files | % of unsupported | sample | example |
|---:|---|---:|---:|---|---|
| 1 | `AST_NAMESPACE` | 301 | 27.4% | AST_NAMESPACE@22 | `wp-includes/PHPMailer/DSNConfigurator.php` |
| 2 | `AST_CLASS(extends)` | 227 | 20.7% | AST_CLASS@21 (extends) | `wp-admin/includes/class-automatic-upgrader-skin.php` |
| 3 | `AST_CONST(engine constant)` | 65 | 5.9% | AST_CONST@142 (engine constant): JSON_HEX_TAG | `wp-admin/admin-header.php` |
| 4 | `special variable $_GET` | 56 | 5.1% | special variable $_GET | `wp-admin/admin.php` |
| 5 | `AST_USE` | 43 | 3.9% | AST_USE@8 | `wp-includes/SimplePie/library/SimplePie.php` |
| 6 | `special variable $_REQUEST` | 41 | 3.7% | special variable $_REQUEST | `wp-admin/admin-ajax.php` |
| 7 | `AST_FUNC_DECL(nested)` | 36 | 3.3% | AST_FUNC_DECL@249 (nested) | `wp-admin/includes/export.php` |
| 8 | `AST_NAME(type)` | 34 | 3.1% | AST_NAME@304 (type) | `wp-includes/abilities-api.php` |
| 9 | `special variable $GLOBALS` | 32 | 2.9% | special variable $GLOBALS | `cat-probe.php` |
| 10 | `AST_CLASS(abstract)` | 29 | 2.6% | AST_CLASS@10 (abstract) | `wp-admin/includes/class-wp-privacy-requests-table.php` |
| 11 | `AST_CLASS_CONST_GROUP` | 28 | 2.6% | AST_CLASS_CONST_GROUP@29 | `wp-includes/abilities-api/class-wp-ability.php` |
| 12 | `special variable $_SERVER` | 21 | 1.9% | special variable $_SERVER | `wp-admin/edit-form-advanced.php` |
| 13 | `AST_CLASS(nested)` | 18 | 1.6% | AST_CLASS@339 (nested) | `wp-admin/includes/deprecated.php` |
| 14 | `special variable $_POST` | 15 | 1.4% | special variable $_POST | `wp-admin/authorize-application.php` |
| 15 | `AST_ASSIGN(destructuring)` | 14 | 1.3% | AST_ASSIGN@64 (destructuring) | `sockets-probe.php` |
| 16 | `AST_CAST(object)` | 12 | 1.1% | AST_CAST@46 (object) | `wp-admin/includes/class-wp-site-health-auto-updates.php` |
| 17 | `AST_PROP(dynamic name)` | 12 | 1.1% | AST_PROP@213 (dynamic name) | `wp-admin/includes/class-wp-list-table.php` |
| 18 | `AST_ASSIGN_OP(??= on AST_STATIC_PROP)` | 9 | 0.8% | AST_ASSIGN_OP@83 (??= on AST_STATIC_PROP) | `wp-admin/includes/class-wp-site-health.php` |
| 19 | `AST_UNARY_OP(@)` | 8 | 0.7% | AST_UNARY_OP@297 (@) | `wp-admin/includes/plugin.php` |
| 20 | `AST_CLASS_CONST` | 7 | 0.6% | AST_CLASS_CONST@407 | `wp-admin/includes/schema.php` |

#### Top 30 missing builtins, all parsed files

559 distinct missing functions; sorted by files calling it descending, then call sites descending, then name. "lowered files": of those, how many already pass `lowerB1File`.

| # | function | files | call sites | lowered files |
|---:|---|---:|---:|---:|
| 1 | `in_array()` | 328 | 1196 | 43 |
| 2 | `printf()` | 254 | 754 | 113 |
| 3 | `substr()` | 202 | 2365 | 16 |
| 4 | `array_merge()` | 200 | 565 | 20 |
| 5 | `explode()` | 194 | 474 | 12 |
| 6 | `preg_match()` | 187 | 620 | 9 |
| 7 | `function_exists()` | 184 | 605 | 36 |
| 8 | `exit()` | 177 | 414 | 31 |
| 9 | `class_exists()` | 173 | 207 | 14 |
| 10 | `preg_replace()` | 152 | 456 | 15 |
| 11 | `strpos()` | 113 | 328 | 8 |
| 12 | `array_filter()` | 109 | 184 | 7 |
| 13 | `array_values()` | 107 | 228 | 7 |
| 14 | `array_unique()` | 92 | 227 | 9 |
| 15 | `file_exists()` | 85 | 241 | 9 |
| 16 | `time()` | 84 | 262 | 2 |
| 17 | `dirname()` | 77 | 176 | 4 |
| 18 | `md5()` | 74 | 118 | 2 |
| 19 | `basename()` | 74 | 116 | 24 |
| 20 | `clone()` | 60 | 154 | 1 |
| 21 | `parse_url()` | 59 | 115 | 1 |
| 22 | `strtoupper()` | 58 | 124 | 1 |
| 23 | `header()` | 57 | 131 | 8 |
| 24 | `ob_start()` | 56 | 107 | 3 |
| 25 | `compact()` (frame-sensitive: declined as `AST_CALL(compact)`) | 51 | 130 | 0 |
| 26 | `rtrim()` | 51 | 87 | 5 |
| 27 | `strip_tags()` | 51 | 76 | 6 |
| 28 | `array_shift()` | 50 | 81 | 2 |
| 29 | `urlencode()` | 48 | 117 | 2 |
| 30 | `array_diff()` | 48 | 71 | 2 |

#### Top 30 missing builtins in lowered files

The calls that stop the 986 files that already pass `lowerB1File` at run time (`Call to undefined function`); 92 distinct functions, same sort.

| # | function | lowered files | call sites |
|---:|---|---:|---:|
| 1 | `printf()` | 113 | 176 |
| 2 | `in_array()` | 43 | 72 |
| 3 | `function_exists()` | 36 | 51 |
| 4 | `exit()` | 31 | 34 |
| 5 | `basename()` | 24 | 26 |
| 6 | `array_merge()` | 20 | 30 |
| 7 | `substr()` | 16 | 75 |
| 8 | `preg_replace()` | 15 | 26 |
| 9 | `class_exists()` | 14 | 15 |
| 10 | `explode()` | 12 | 17 |
| 11 | `file_exists()` | 9 | 13 |
| 12 | `preg_match()` | 9 | 13 |
| 13 | `array_unique()` | 9 | 9 |
| 14 | `strpos()` | 8 | 14 |
| 15 | `header()` | 8 | 9 |
| 16 | `array_filter()` | 7 | 11 |
| 17 | `array_values()` | 7 | 8 |
| 18 | `strip_tags()` | 6 | 6 |
| 19 | `rtrim()` | 5 | 10 |
| 20 | `array_reverse()` | 5 | 6 |
| 21 | `strcasecmp()` | 4 | 9 |
| 22 | `dirname()` | 4 | 6 |
| 23 | `end()` | 4 | 6 |
| 24 | `preg_quote()` | 4 | 6 |
| 25 | `array_column()` | 4 | 5 |
| 26 | `array_intersect_key()` | 4 | 5 |
| 27 | `ltrim()` | 4 | 5 |
| 28 | `json_decode()` | 4 | 4 |
| 29 | `gmdate()` | 3 | 11 |
| 30 | `mktime()` | 3 | 6 |

#### Internal errors

- `compileB1`: wp-includes/assets/icon-library-manifest.php: java.lang.IllegalStateException: B1-09 constant pool too large in pl/codeloom/php/b1/Compiled0 (2994 > 2000) at pl.codeloom.php.b1.B1Lint.requireClean(B1Lint.java:322) at pl.codeloom.php.b1.B1Compiler.link(B1Compiler.java:181) at pl.codeloom.php.b1.B1Compiler.compile(B1Compiler.java:138)

### .phpt (`target/phpt`)

| cases | count | share |
|---|---:|---:|
| manifest cases | 7458 | |
| skipped (SKIPIF) | 117 | |
| ran on PHP | 7341 | |
| timed out on PHP | 0 | |
| scanned (runnable) | 7341 | |
| `lowerB1File` lowered | 2582 | 35.2% |
| `lowerB1File` unsupported | 4579 | 62.4% |
| `lowerB1File` compile_fatal | 37 | 0.5% |
| `lowerB1File` parse_error | 143 | 1.9% |
| `lowerB1File` other_error | 0 | 0.0% |
| `lowerFile` lowered (Truffle-level subset) | 634 | 8.6% |
| lowered and `compileB1` clean | 2580 | 35.1% |
| lowered, compiled, no missing builtin call | 992 | 13.5% |

#### By suite

| suite | cases | lowered | unsupported | compile_fatal | parse_error | other_error |
|---|---:|---:|---:|---:|---:|---:|
| `Zend/tests` | 4963 | 1055 | 3736 | 37 | 135 | 0 |
| `ext/json/tests` | 78 | 27 | 51 | 0 | 0 | 0 |
| `ext/pcre/tests` | 145 | 89 | 56 | 0 | 0 | 0 |
| `ext/standard/tests` | 1891 | 1281 | 610 | 0 | 0 | 0 |
| `tests/lang` | 264 | 130 | 126 | 0 | 8 | 0 |

#### Top 20 first-blocker `UnsupportedIr` categories

188 categories over 4579 unsupported cases; sorted by cases descending, then category. A unit counts once, under the first construct the lowerer declines.

| # | category | cases | % of unsupported | sample | example |
|---:|---|---:|---:|---|---|
| 1 | `AST_CONST(engine constant)` | 552 | 12.1% | AST_CONST@3 (engine constant): SORT_STRING | `Zend/tests/array_multisort_exception.php` |
| 2 | `AST_CLASS(extends)` | 279 | 6.1% | AST_CLASS@10 (extends) | `Zend/tests/add_optional_by_ref_arg.php` |
| 3 | `AST_CLASS(trait)` | 225 | 4.9% | AST_CLASS@4 (trait) | `Zend/tests/abstract_implicit.php` |
| 4 | `AST_CLASS(interface)` | 223 | 4.9% | AST_CLASS@2 (interface) | `Zend/tests/bug30922.php` |
| 5 | `AST_NAMESPACE` | 221 | 4.8% | AST_NAMESPACE@2 | `Zend/tests/bug42859.php` |
| 6 | `AST_PROP_ELEM(hooks)` | 137 | 3.0% | AST_PROP_ELEM@4 (hooks) | `Zend/tests/gh18907.php` |
| 7 | `AST_CLASS(enum)` | 133 | 2.9% | AST_CLASS@4 (enum) | `Zend/tests/attributes/allow_dynamic_properties_on_enum.php` |
| 8 | `AST_UNARY_OP(@)` | 125 | 2.7% | AST_UNARY_OP@2 (@) | `Zend/tests/bug32428.php` |
| 9 | `AST_PRINT` | 116 | 2.5% | AST_PRINT@11 | `Zend/tests/assign_property_null_object.php` |
| 10 | `AST_NAME(type)` | 112 | 2.4% | AST_NAME@24 (type) | `Zend/tests/assign_obj_to_ref_inference.php` |
| 11 | `AST_CLASS_NAME` | 110 | 2.4% | AST_CLASS_NAME@19 | `Zend/tests/bug41421.php` |
| 12 | `AST_CLASS_CONST_GROUP` | 107 | 2.3% | AST_CLASS_CONST_GROUP@4 | `Zend/tests/bug35509.php` |
| 13 | `AST_TYPE(object)` | 93 | 2.0% | AST_TYPE@5 (object) | `Zend/tests/gc_051.php` |
| 14 | `AST_CONST_DECL` | 89 | 1.9% | AST_CONST_DECL@3 | `Zend/tests/const_array_with_resource_key.php` |
| 15 | `AST_CLASS(abstract)` | 81 | 1.8% | AST_CLASS@2 (abstract) | `Zend/tests/abstract-static.php` |
| 16 | `special variable $GLOBALS` | 76 | 1.7% | special variable $GLOBALS | `Zend/tests/array_add_indirect.php` |
| 17 | `AST_PARAM(promoted)` | 75 | 1.6% | AST_PARAM@5 (promoted): flags 4097 | `Zend/tests/asymmetric_visibility/cpp_no_type.php` |
| 18 | `AST_CLASS(anonymous)` | 70 | 1.5% | AST_CLASS@3 (anonymous) | `Zend/tests/bug72594.php` |
| 19 | `AST_ASSIGN(destructuring)` | 65 | 1.4% | AST_ASSIGN@4 (destructuring) | `Zend/tests/bug60169.php` |
| 20 | `AST_TYPE_UNION(type)` | 63 | 1.4% | AST_TYPE_UNION@3 (type) | `Zend/tests/gh11488.php` |

#### Top 30 missing builtins, all parsed cases

429 distinct missing functions; sorted by cases calling it descending, then call sites descending, then name. "lowered cases": of those, how many already pass `lowerB1File`.

| # | function | cases | call sites | lowered cases |
|---:|---|---:|---:|---:|
| 1 | `printf()` | 224 | 499 | 39 |
| 2 | `set_error_handler()` | 182 | 203 | 69 |
| 3 | `unserialize()` | 173 | 324 | 87 |
| 4 | `fopen()` | 164 | 174 | 80 |
| 5 | `print_r()` | 132 | 276 | 73 |
| 6 | `error_reporting()` | 124 | 155 | 4 |
| 7 | `serialize()` | 122 | 188 | 36 |
| 8 | `fclose()` | 109 | 117 | 47 |
| 9 | `get_class()` (frame-sensitive: declined as `AST_CALL(get_class)`) | 94 | 178 | 0 |
| 10 | `spl_autoload_register()` | 89 | 91 | 26 |
| 11 | `chr()` | 87 | 321 | 68 |
| 12 | `preg_match()` | 77 | 253 | 43 |
| 13 | `json_encode()` | 70 | 165 | 15 |
| 14 | `clone()` | 70 | 123 | 14 |
| 15 | `bin2hex()` | 54 | 187 | 29 |
| 16 | `var_export()` | 50 | 294 | 21 |
| 17 | `register_shutdown_function()` | 49 | 63 | 33 |
| 18 | `range()` | 46 | 93 | 25 |
| 19 | `exit()` | 44 | 55 | 17 |
| 20 | `class_alias()` | 38 | 42 | 11 |
| 21 | `ob_start()` | 36 | 47 | 18 |
| 22 | `unlink()` | 35 | 39 | 21 |
| 23 | `json_decode()` | 33 | 91 | 16 |
| 24 | `extract()` (frame-sensitive: declined as `AST_CALL(extract)`) | 33 | 78 | 0 |
| 25 | `array_walk()` | 33 | 69 | 22 |
| 26 | `array_chunk()` | 32 | 98 | 32 |
| 27 | `file_put_contents()` | 32 | 60 | 7 |
| 28 | `array_multisort()` | 32 | 43 | 7 |
| 29 | `strip_tags()` | 30 | 63 | 28 |
| 30 | `preg_match_all()` | 29 | 68 | 12 |

#### Top 30 missing builtins in lowered cases

The calls that stop the 2582 cases that already pass `lowerB1File` at run time (`Call to undefined function`); 335 distinct functions, same sort.

| # | function | lowered cases | call sites |
|---:|---|---:|---:|
| 1 | `unserialize()` | 87 | 157 |
| 2 | `fopen()` | 80 | 84 |
| 3 | `print_r()` | 73 | 132 |
| 4 | `set_error_handler()` | 69 | 72 |
| 5 | `chr()` | 68 | 284 |
| 6 | `fclose()` | 47 | 53 |
| 7 | `preg_match()` | 43 | 101 |
| 8 | `printf()` | 39 | 144 |
| 9 | `serialize()` | 36 | 60 |
| 10 | `register_shutdown_function()` | 33 | 46 |
| 11 | `array_chunk()` | 32 | 98 |
| 12 | `bin2hex()` | 29 | 144 |
| 13 | `strip_tags()` | 28 | 60 |
| 14 | `settype()` | 28 | 29 |
| 15 | `vprintf()` | 26 | 50 |
| 16 | `spl_autoload_register()` | 26 | 26 |
| 17 | `range()` | 25 | 56 |
| 18 | `array_walk()` | 22 | 43 |
| 19 | `var_export()` | 21 | 198 |
| 20 | `fdiv()` | 21 | 50 |
| 21 | `array_merge_recursive()` | 21 | 48 |
| 22 | `unlink()` | 21 | 22 |
| 23 | `preg_replace()` | 20 | 43 |
| 24 | `array_walk_recursive()` | 19 | 41 |
| 25 | `file_get_contents()` | 19 | 20 |
| 26 | `fprintf()` | 18 | 63 |
| 27 | `array_splice()` | 18 | 31 |
| 28 | `ob_start()` | 18 | 21 |
| 29 | `pack()` | 17 | 108 |
| 30 | `unpack()` | 17 | 94 |

#### Internal errors

- `compileB1`: ext/standard/tests/array/max_variation1.php: java.lang.IllegalStateException: B1-09 constant pool too large in pl/codeloom/php/b1/Compiled0 (3963 > 2000) at pl.codeloom.php.b1.B1Lint.requireClean(B1Lint.java:322) at pl.codeloom.php.b1.B1Compiler.link(B1Compiler.java:181) at pl.codeloom.php.b1.B1Compiler.compile(B1Compiler.java:138)
- `compileB1`: ext/standard/tests/array/min_variation1.php: java.lang.IllegalStateException: B1-09 constant pool too large in pl/codeloom/php/b1/Compiled0 (3963 > 2000) at pl.codeloom.php.b1.B1Lint.requireClean(B1Lint.java:322) at pl.codeloom.php.b1.B1Compiler.link(B1Compiler.java:181) at pl.codeloom.php.b1.B1Compiler.compile(B1Compiler.java:138)
