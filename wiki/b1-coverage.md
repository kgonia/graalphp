# B1 coverage dashboard (W3-3b update 2026-11-28; W3-1 baseline 2026-11-27)

**W3-3b update** (the remaining shared extensions, [b1-plan.md §5](b1-plan.md#5-progress--test-state-log)): B1 now
registers **568** builtins (**295** at W3-3a, 40 at W3-1). Serialize, date/time, files and streams, MySQLi, cURL,
`strip_tags`, the URL functions, `sscanf`, `pack`, passwords, the random functions and the remaining array builtins
moved into `pl.codeloom.php.core`, shared with Truffle PHP. The headline numbers below are W3-3b with W3-3a in
parentheses; the [scan report](#scan-report) is the W3-3b rerun (byte-identical across two JVMs, on the final
build); [W3-3b findings](#w3-3b-findings) lists what moved, what B1 declines and what was found. The W3-3a and W3-1
text below is kept as written for those baselines.

**W3-3a update** (shared builtins core, [b1-plan.md §5](b1-plan.md#5-progress--test-state-log)): B1 now registers
**295** builtins (**40** at W3-1). Their string, encoding, math, sort, PCRE, JSON, mbstring, HTML, sprintf and timezone logic
lives in `pl.codeloom.php.core`, which B1 shares with Truffle PHP behind the `PhpHost` seam. The numbers below are W3-3a with W3-1 in parentheses; the [scan report](#scan-report) is
the W3-3a rerun (16 s, heap peak 309 MB, byte-identical across four runs, the last on the final build); [W3-3a findings](#w3-3a-findings)
lists what moved and what did not. The W3-1 text below is kept as written for that baseline.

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
| `lowerFile` lowered (Truffle-level subset) | 109 (5.2%) (W3-3a: same) | 634 (8.6%) (same) |
| **`lowerB1File` lowered (B1 level)** | **1,011 (48.5%)** (1,010, 48.5%) | **2,984 (40.6%)** (2,980, 40.6%) |
| ... and `compileB1` clean | 1,010 (1,009) | 2,982 (2,978) |
| ... and no call to a missing builtin | **968 (46.4%)** (932, 44.7%) | **2,614 (35.6%)** (2,209, 30.1%) |
| `UnsupportedIr` / `PhpCompileFatal` / `ZendCompileError` / other | 1,073 / 0 / 0 / 0 (1,074 / 0 / 0 / 0) | 4,177 / 37 / 143 / 0 (4,181 / 37 / 143 / 0) |
| distinct missing builtins (all units / lowered units) | 229 / 14 (369 / 32) | 142 / 96 (217 / 159) |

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
| **W3-3a** default | `Zend/tests/{gc,exceptions,generators,fibers}` | 8 | **142** | 261 | **0** | **0** | **0** | 18 s |
| **W3-3a** `--extended` | same | 8 | 169 | 197 | 37 | 0 | 0 | 37 s |
| **W3-3a `--extended`** | **all 5 suites (7,341)** | 8 | **2,071** | 4,329 | 921 | 20 | 0 | 388 s |
| **W3-3a audit fixes** default | `Zend/tests/{gc,exceptions,generators,fibers}` | 8 | **142** | 261 | **0** | **0** | **0** | 24 s |
| **W3-3a audit fixes** `--extended` | same | 8 | 169 | 197 | 37 | 0 | 0 | 32 s |
| **W3-3a audit fixes `--extended`** | **all 5 suites (7,341)** | 8 | **2,073** | 4,330 | 918 | 20 | 0 | 542 s |
| **W3-3b** default | `Zend/tests/{gc,exceptions,generators,fibers}` | 8 | **142** | 261 | **0** | **0** | **0** | 23 s |
| **W3-3b** `--extended` | same | 8 | 169 | 199 | 35 | 0 | 0 | 31 s |
| **W3-3b `--extended`** | **all 5 suites (7,341)** | 8 | **2,416** | 4,340 | 564 | 20 | 1 | 445 s |

The W3-3b rows ran on the final W3-3b standalone classes (`target/b1-standalone/d74bdfee2cb3402390ca74c97d91fa18`)
on CPUs 0-13; peak cgroup memory 505 MiB default, 432 MiB `--extended` four directories, 821 MiB `--extended --all`.
Case by case against the W3-3a audit-fix rows: default mode changed no outcome; `--extended` four directories moved
2 diff → unsupported (`exceptions/bug72581`, `gc/gc_043`: they called the missing `unserialize()`, and B1 now
declines what they unserialize); `--all` is in [W3-3b findings](#w3-3b-findings).

The W3-3a rows ran on the final W3-3a standalone classes (`target/b1-standalone/b8b8bb4d58284399ab16c2d1e5f0dd18`),
on CPUs 14-21; their peak cgroup memory was 403 MiB default, 417 MiB `--extended` four directories and 744 MiB
`--extended --all`. The audit-fix rows ran on `target/b1-standalone/e3ad671da1bd4956b0a953099e120337` on CPUs 6-13,
beside the Truffle smoke run, hence the longer walls; the two four-directory runs were repeated on the final classes
(`5d317c2f09e341c2b3fa87c509c89da3`, which differ only by a renamed local), case by case identical. The audit-fix
rows' peak cgroup memory was 499 MiB default, 439 MiB `--extended` four directories and 832 MiB `--extended --all`.
Case by case against the W3-3a run: the four-directory runs changed no outcome; `--all` lost no pass and gained no
error. 2 cases went diff → pass: `array/gh14775` (`range()` with a `PHP_INT_MIN` step) and `strings/bug71969`
(`str_replace` over array subjects). 1 went diff → unsupported: `array_walk/bug61730`, whose callback unsets
elements through a reference. The held array now separates, so B1 declines the case where it used to iterate wrongly.
Default mode over all suites was not rerun at W3-3a. Per suite at W3-3a under `--extended` is in
[W3-3a findings](#w3-3a-findings).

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
  "no call to a missing builtin" row (992 cases) bounds what can pass before W3-3a.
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

## W3-3b findings

W3-3b added 273 B1 builtins (295 → **568**) and moved the rest of the extensions the W3-3 brief names into
`pl.codeloom.php.core`, where B1 and Truffle PHP share one implementation behind `PhpHost`. B1's registry by module:
string 88, mysqli 85, array 65 + 14 (`B1ArrayExtraBuiltins`), file system 41, streams 40, math 35, cURL 35, core 34,
date 23, type 22, output 17, random 13, PCRE 11, system 11, mb 10, password 6, HTML 5, JSON 4, URL 3, serialize 2,
text 2, binary 2. `extension_loaded()` now answers true for `curl`, `mysqli` and `random` (the reference loads them).
The work ran as seven parallel extractions on one foundation and was merged file by file
(`target/w3-3b/merge.py`); the agents' probes and oracle evidence are in `target/w3-3b/agents/<extension>/`.

1. **What moved, by extension** (new core classes; the Truffle file is now a thin delegate):
   - **Serialize**: `SerializeCore` (php `var.c`), `Unserializer` (`var_unserializer.re`: back-references, the
     release and destructor order on corrupt input, delayed `__wakeup`/`__unserialize`, `allowed_classes`,
     `max_depth`, `unserialize_callback_func`), `IniQuantity`, `php-classes.txt` (the reference's 255 built-in
     classes). `Serialization.java` lost 1,712 lines. B1 gained `__PHP_Incomplete_Class` (`B1IncompleteObject`).
   - **Date/time**: `Timelib`, `DateParser` / `DateRegex` / `DateGrammar` (strtotime, `date_parse`,
     `date_parse_from_format`), `DateFormat` (`date`, `idate`), `DateStrftime` (glibc's C locale), `DateZones`,
     `DateTimeCore` (Truffle's DateTime prelude); `DateCore` rewritten. PHP's bundled timezone database (2026.6) is
     the spec, not the JDK's (2026b): they disagree on 129 zone names, some for current dates (Canada's zones from
     2026-11-01, Casablanca from 2026-09-20), so `tz-tables.txt` now carries PHP's own transitions and yearly rule
     (131 → 361 KB). 0 differences against PHP over 66,778 transitions (598 zones, 1890-2110) and ~22,500 fuzzed
     strtotime/date_parse inputs. `CoreState.timezone` keeps the name as set.
   - **Files and streams**: `PhpStream` (php-src's buffered stream layer), `PhpStreams` (plain, memory/temp/input,
     stdio, output, directory), `StreamCore`, `FileCore`, `FileLocks`, `StreamContextCore`, `CsvCore`, and the
     file-system seam `PhpFile` / `PhpFileSystem` (Truffle: `TruffleFileSystem` over `TruffleFile`; B1:
     `B1FileSystem` over `java.nio`, with the request's own cwd and lock table). `PhpResource` moved to core and is
     reference-counted on B1: the last release closes the stream, as `zend_list_free` does. Sockets, SSL and
     `proc_open` pipes stay Truffle-only, on the core `PhpStream`. B1 resource values (`B1Resources`): `gettype`,
     `var_dump`/`print_r`, casts, comparison, the array-offset warning, `var_export`'s NULL; ids as php-cli's (the
     default context takes 4 on first use, the first stream is 5).
   - **MySQLi**: `MysqlWire` (protocol constants, packet parsers, text and binary row decoders, `COM_*` and
     `COM_STMT_EXECUTE` builders), `MysqlDriver` (the only class touching MariaDB Connector/J), `MysqlCore` (links,
     report modes, mysqlnd's connection state machine), `MysqlResult`, `MysqlStatement`. 85 functions on both
     runtimes (Truffle had 31), prepared statements included; `mysqli`, `mysqli_result`, `mysqli_stmt` and a
     catchable `mysqli_sql_exception` on B1; 79 constants; the 106 mysqli rows of `params.txt` from a mysqli-enabled
     build of the pinned reference image (`w3-3b-php-mysqli:8.5`, `target/w3-3b/agents/mysqli/`). The standalone
     verifier puts the Connector/J jar on its class paths; without it a connect fails cleanly (errno 2002).
   - **cURL**: `CurlCore`, `CurlOptions`, `CurlInfo`, `CurlMulti`, `CurlShare`, `CurlState`, `CurlUpcalls`,
     `CurlStream`, `HeldValues` over the existing `CurlNative` / `CurlConstants`; `CurlFunctions.java` 2,890 → 747
     lines and its 16 ambient context lookups gone (a handle keeps its host; upcalls find their request through the
     userdata). B1: 35 functions, `CurlHandle` / `CurlMultiHandle` / `CurlShareHandle` /
     `CurlSharePersistentHandle` / `CURLFile` / `CURLStringFile`, all 678 `CURL*` constants; callbacks counted as
     php-src counts them. A loopback HTTP test (JDK `HttpServer`) checks transfers, callbacks and object lifetimes
     against the PHP oracle's run of the same script.
   - **Strings, URLs, binary, passwords**: `StripTagsCore`, `UrlCore` (`parse_url`; `parse_str` as
     `php_default_treat_data`, which Truffle's CGI request parsing now shares; `http_build_query` over the
     accessible properties), `ScanfCore`, `PackCore`, `PasswordCore`, and `Argon2` (libargon2's RFC 9106 algorithm
     with its own BLAKE2b: the reference has argon2i/argon2id, neither runtime did; it verifies 9 oracle hashes).
     `parse_str` is no longer frame-sensitive in the lowering (PHP 8 requires its result argument).
   - **Random, arrays, system**: `RandomCore` (php-src's MT19937 in both modes, `mt_rand`/`rand` range scaling,
     `random_int`/`random_bytes` from a per-request CSPRNG, `lcg_value`, `uniqid`, the MT-driven `shuffle` /
     `str_shuffle` / `array_rand`); Truffle's `mt_rand` was `Math.random()`, so seeded sequences now match PHP on
     both runtimes. `ArrayCore` (the user-callback diff/intersect family, `array_multisort`), `SystemCore`
     (`strtok`, `setlocale` with the reference's C/POSIX/C.UTF-8 locales, `settype`, `php_uname`, `getenv`),
     `IniCore` (`parse_ini_string`, Truffle's whole INI scanner and parser).
2. **Requests.** Every extension's per-request state is a `CoreState` field (`XxxCore.State`). `holdsHandles()`
   is true while a stream, directory, connection or cURL handle is open, and B1's `freezePureData` then refuses;
   `close()` releases them all at shutdown; `restore()` resets what a request set (an unseeded RNG, `strtok`,
   `setlocale`, report modes) and closes Request 1's leftovers before Request 2. `W3ExtensionsTest` checks this per
   extension (open stream and link refuse a snapshot, `restoreFrom` closes them, two threads seeded alike give
   independent identical sequences, timezone and RNG don't reach the next request).
3. **Fixed in W3-3b on Truffle PHP** (found by the extractions): seeded `mt_rand`/`shuffle`/`array_rand`;
   `uniqid`'s more_entropy format; `array_merge_recursive`/`array_replace_recursive` reference handling;
   `strip_tags` on `<a/b>`, `<a/ >`, `<>`; `parse_str`'s parser; `pack` with `*` running `__toString` twice; the
   "could not be converted to int/float" warning in `PhpHost.toLong`/`toDouble`; the timezone database; a
   DirectoryIterator that passed opendir's warning to user handlers (`bug44295`); the GLOB_* constants.
4. **Fixed in the merge** (found by the final verification): the shared `glob()` read `\` as an escape, so on a
   Windows host a `C:\...` pattern matched nothing (Truffle smoke `curl` and `files` left their temp directories);
   it now separates path segments there, as PHP for Windows does. The shared `array_multisort` read the arrays'
   buckets after sorting, so a comparison whose `__toString` emptied them crashed Truffle (`gh22678`) and could
   reorder a replaced array on B1; it now takes them first and restructures only an array still in its variable,
   as php-src does (`w3_3b_arrays_multisort`). B1's `define()` of a resource didn't count it, so the stream closed
   at once and shutdown released it twice (`w3_3b_files_define`); a resource inside an array constant is declined.
5. **Declined on B1** (`Unsupported`, never a wrong answer): DateTime and the object-based `date_*`/`timezone_*`
   functions (internal objects lack date-aware comparison, clone and debug properties); mysqli's object API,
   `MYSQLI_ASYNC`, `MYSQLI_CLIENT_SSL`, `fetch_object` into a class; cURL's stream options (`CURLOPT_FILE` and kin)
   and CURLFile uploads; the http/ftp/data/glob/phar/zlib wrappers, `php://fd`, `php://filter`, include-path flags,
   context notifications, glob character classes, `stream_get_wrappers`; built-in classes and enums B1 doesn't
   define in `unserialize`, `Serializable` (B1 has no `implements` beyond the modelled interfaces); `array_rand` of
   one key from an array with holes, `random_bytes` over 64 MiB, `settype(..., 'object')`. Not wired on B1:
   `fscanf`, `parse_ini_file`, `umask`, the STDIN/STDOUT/STDERR constants, `dir()`, sockets and processes.
6. **Reported, not fixed** (pre-existing; found while extracting or verifying):
   - `src/test/resources/b1/w3_3_strings.stdout` lost its one `\r` (from `nl2br("\r\n")`) when W3-3a committed it
     (`* text=auto eol=lf`): `stringsHtmlMbSprintfArraysAndOutputMatchPhp` and the standalone verifier fail in any
     fresh checkout; only this checkout's working copy has the byte. `*.stdout -text` would fix it.
   - `CompilationTest` / `WeekTwoBenchParityTest` need gitignored inputs (`bench/gate1/corpus.php`,
     `bench/gate1/wordpress/`, `target/gate2/wordpress/`) a fresh worktree lacks.
   - B1's `.=` copies the string: `Zend/tests/concat/concat_003.php` (220,000 appends) takes 563 s on B1 and is the
     batch's new timeout (it was a diff while `microtime()` was missing).
   - B1: `==` of two objects of one class calls `__toString`; `array_replace` loses the next free key;
     `B1Array.removeAt` doesn't move the iteration cursor; `count_chars`, `set_error_handler` and
     `debug_zval_dump` are missing; `is_callable("A::b")` is false; the lowering lacks `<=>`, `...$x` unpacking and
     string `range()`; a variable argument stays alive until after a call whose later argument has side effects
     (W3-3a's `str_replace`/`strtr` too), and exception traces don't hold call arguments, so a destructor can run
     later than PHP's.
   - Both runtimes: PHP 8.5's "unexpected NAN value was coerced to string" warning; `PHP_VERSION` 8.5.12.
   - Truffle PHP: resources are freed by the JVM collector, not at their last reference; `get_debug_type()` of a
     resource is "resource"; a resource array offset throws; cURL handles don't count the objects they hold (their
     destructors run early); serialize reuses object ids and runs destructors at other times for temporaries;
     `define()` of a defined constant gives no warning; a `chunk_size` output handler doesn't run on a warning;
     `json_encode(DateTime)` is `{}`; `error_log` timestamps use the JDK's zones.
   - Hazard: `B1RequestContext.Unsupported` extends `UnsupportedOperationException`, which core catch blocks
     swallow; a decline raised inside one would become a warning (the files code keeps `unmodeled()` outside them).
7. **`B1BatchMain --extended --all`**: 2,073 → **2,416** passing cases. Per suite:

   | suite | pass | unsupported | diff | error | timeout |
   |---|---:|---:|---:|---:|---:|
   | `Zend/tests` | 891 (859) | 3,726 | 328 | 17 | 1 |
   | `ext/standard/tests` | 1,208 (904) | 465 | 215 | 3 | 0 |
   | `ext/pcre/tests` | 128 (124) | 14 | 3 | 0 | 0 |
   | `ext/json/tests` | 48 (46) | 23 | 7 | 0 | 0 |
   | `tests/lang` | 141 (140) | 112 | 11 | 0 | 0 |

   Case by case against W3-3a (`target/w3-3b/batch-transitions.txt`): 2,066 pass → pass, 325 diff → pass,
   25 unsupported → pass; the 20 internal errors are W3-3a's 20. **7 passes lost**, all accidental: serialize cases
   where PHP dies (exit 255, no output) and W3-3a's B1 died on the undefined `unserialize()`; B1 now declines the
   built-in classes they unserialize (`serialize/bug67072`, `bug69152`, `bug69793`, `bug70963`, `bug71311`,
   `bug71313`, `Zend/tests/serialize/bug70121`). 29 diff → unsupported (14 serialize, 5 `array_walk`/array, 2
   `settype`, and singles), 1 unsupported → diff (`serialize/bug70213`), and **1 diff → timeout**:
   `concat/concat_003` now gets past `microtime()` and B1's quadratic `.=` takes 563 s (item 6).
8. **Truffle PHP** (`tests/phpt/run.sh --reuse-oracle`, CPUs 0-13): **5,742 → 5,756 / 7,341** strict (5,868
   lenient). Case by case, 14 cases pass in both full runs that failed at W3-3a (`Zend/tests/bug30998`, `bug70398`,
   `exceptions/bug54043`, `array/array_replace_merge_recursive_ref`, `array/gh19300_2`, `serialize/bug70172_2`,
   `serialize/bug72663`, `strings/bug53319`, `md5_file`, `sha1_file`, `parse_str_basic4`, `strip_tags_variation2`,
   `tests/lang/038`, `039`); 0 real regressions. Five cases print a random outcome that the extracted oracle stores
   literally (`str_shuffle('123')` → `"132"`, `array_rand`, `rand()`, two `random_int` constants), so they pass or
   fail by chance on any engine. Smoke **226/233**, the same 7 failures as W3-3a.

## W3-3a findings

W3-3a added 255 B1 builtins (40 → 295: string 88, array 67, math 35, core 34, type 22, output 17, PCRE 11, mb 10,
HTML 5, JSON 4, date 2). It also lowered three new constructs, in extended lowering only: engine constants
(`AST_CONST` → `CoreConstants`), `implements JsonSerializable` and `catch (JsonException)`. `lowerFile` is
unchanged (109 / 634 above).

1. **Scan.** Lowered units rose from 986 to 1,010 WordPress files and from 2,582 to 2,980 `.phpt` cases. Units with
   no call to a missing builtin rose from 696 to 932 files and from 992 to 2,209 cases. `AST_CONST(engine constant)`
   is no longer a first blocker; at W3-1 it was the top one in `.phpt` (552 cases) and blocked 65 WordPress files.
   The top blockers left are OOP and namespaces, which are W3-4's work:
   - WordPress: `AST_NAMESPACE` 301 files, `AST_CLASS(extends)` 228.
   - `.phpt`: `extends` 280 cases, `trait` 259, `interface` 223, `AST_NAMESPACE` 221.
2. **Missing builtins now.** The top missing builtins are the extensions W3-3a did not share (item 6):
   - WordPress, all files: `exit` 177, `file_exists` 85, `time` 84, `clone` 60, `parse_url` 59, `compact` 51
     (frame-sensitive), `strip_tags` 51, `serialize` 47.
   - WordPress, lowered files: `exit` 36, `file_exists` 14, `strip_tags` 8, `spl_autoload_register` 4.
   - `.phpt`, all cases: `set_error_handler` 182, `unserialize` 173, `fopen` 164, `serialize` 122, `fclose` 109.
3. **`B1BatchMain --extended --all`**: 977 → **2,071** passing cases. Per suite:

   | suite | pass | unsupported | diff | error | timeout |
   |---|---:|---:|---:|---:|---:|
   | `Zend/tests` | 859 (754) | 3,718 | 369 | 17 | 0 |
   | `ext/standard/tests` | 902 (124) | 462 | 524 | 3 | 0 |
   | `ext/pcre/tests` | 124 (3) | 14 | 7 | 0 | 0 |
   | `ext/json/tests` | 46 (0) | 23 | 9 | 0 | 0 |
   | `tests/lang` | 140 (96) | 112 | 12 | 0 | 0 |

   Case by case against W3-1:
   - **Gains**: 972 pass → pass, 819 diff → pass, 280 unsupported → pass.
   - **Four-directory runs**: the default run is still **142/142** with 0 outcome changes. The `--extended` run
     went from 161 to 169 passing cases with 0 passes lost. Its 4 diff → unsupported cases are ini settings B1
     does not model: `zend.exception_string_param_max_len`, `fiber.stack_size` twice and `zend.enable_gc`.
   - **5 passes lost.** Each W3-1 "pass" was an accident: the script died with `Call to undefined function` at the
     point where PHP's expected output also stopped.
     - `Zend/tests/bug79783.php` now runs and diffs. PHP compiles `strlen()` as a special function, so passing its
       result by reference is "could not be passed by reference"; B1 still gives the generic notice.
     - `closures/gh12073.php` and `tests/lang/bug45392.php` lower `memory_limit`, which B1 now declines.
     - `exception_ignore_args.php` uses an ini setting B1 does not model.
     - `array/prev_error3.php` calls `prev()` of a non-array, which B1 declines.
   - **83 cases moved to unsupported** (77 diff, 4 pass, 2 error). All 83 are explicit runtime declines of corners
     the W3-3a builtins do not model; none is a crash or a wrong answer. Rerun with the reason printed
     (`target/w3-3/declined/why.txt`):

     | count | declined corner |
     |---:|---|
     | 17 | `array_merge_recursive` |
     | 15 | `ini_get` / `ini_set` of a setting B1 does not model, or lowering `memory_limit` |
     | 9 | string `range()` |
     | 8 | `substr_replace()` of arrays |
     | 6 | structural changes behind a by-reference `foreach` |
     | 6 | `next()` / `prev()` / `array_shift()` of a non-array |
     | 4 | `print_r()` of objects |
     | 4 | `array_walk()` of an object or value |
     | 4 | `array_replace_recursive` |
     | 4 | `array_column()` of objects |
     | 3 | `is_callable()` with `$syntax_only` or `$callable_name` |
     | 1 | `constant()` of a class constant |
     | 1 | `asort()` of an array its callback changed |
     | 1 | `array_sum()` of string elements |

     The 2 error → unsupported cases are W3-1's `array_next_error{1,2}` crash (`B1Array` cast to `B1Ref`).
   - **2 new internal errors.** Both are pre-existing bugs that W3-3a code now reaches:
     - `Zend/tests/dereference/dereference_002.php`: NPE from a method call on a non-object.
     - `ext/standard/tests/strings/str_pad_variation1.php`: `NegativeArraySizeException`, the same overflow Truffle
       PHP hits on that case.

     The other 18 errors are W3-1's (finding 1).
4. **Fixed in W3-3a** (found by the batch on the W3-3a build):
   - `B1Bytes`'s single-byte cache mapped bytes 0..9 to the strings `"0"`..`"9"`, so `sprintf("%c", 9)` gave `"9"`.
     This was pre-existing; the new builtins exposed it.
   - `range()` and `array_pad()` now enforce php-src's size limit (`HT_MAX_SIZE`, with the same messages).
   - A by-reference `foreach` over an array changed behind it no longer loops forever; B1 now declines it.
   - Lowering `memory_limit` is declined. B1 enforces no limit, so PHP would end the script where B1 would not.
5. **Not fixed** (reported only): B1-09 on 3 large literal arrays (unchanged), the 18 W3-1 internal errors, the 2 new
   ones above, and the `strlen()` special-function rule.
6. **Not shared yet.** These parts of the W3-3 brief are not done; each runtime keeps its own code, or B1 lacks the
   function:
   - **Serialize.**
   - **Date/time**: only the default timezone is shared (`DateCore`); `date`, `gmdate`, `mktime` and `strtotime`
     are not.
   - **Files and streams.**
   - **MySQLi/PDO**: only `MysqlCharsets` moved to core.
   - **cURL functions**: only `CurlNative` and `CurlConstants` moved to core.
   - **One shared `ob_*` stack**: each runtime keeps its own; B1's flushes at shutdown and runs handlers there.
   - **Other functions**: `strip_tags`, the URL functions, `pack`/`unpack`, `sscanf`, the random functions,
     `array_multisort`, `array_walk_recursive`, `array_rand`, `shuffle`, `str_shuffle`, the `array_udiff` family,
     `get_class_methods`, `ob_get_status` and `json_validate` (which Truffle PHP lacks too).
7. **Neon audit round 1 fixes** (6 P0, 6 P1, the P2 cleanups; 2026-11-28). Each behaviour was checked on PHP
   8.5.13; `src/test/resources/b1/w3_3_fixes.php` prints them and is byte-identical on B1 (the W3-3a classes
   before the fixes fail it).
   - **Output buffers.** A handler's callback is released when its level goes, whatever the handler did. As in
     `php_output_handler_op`, a handler that throws or returns false is disabled: its bytes pass on, the exception
     is raised once the level is popped, and later output goes to the level below. A result that is not a string
     is converted while the handler still counts as running. `ob_start('Class::method')` calls the checked target
     (it was "Call to undefined function"). Starting, flushing, cleaning or ending a buffer from a running handler
     is PHP's fatal "Cannot use output buffering in output buffering display handlers"; B1 has no fatal errors
     and declines it before anything changes.
   - **Shutdown** follows `php_request_shutdown`: destructors first, then the output handlers, which still see
     the globals, statics and constants (they were already freed). An object a handler leaves in one of them is
     never destructed, as in PHP (`zend_deactivate` runs no PHP code); this no longer trips "incomplete PHP
     shutdown". A diagnostic with no PHP frame says `in Unknown on line 0` (it was an NPE).
   - **Ownership (D17).** Builtins that run PHP code now hold the arguments they borrowed, as php-src's call frame
     does: `preg_replace*` (callback, patterns, subjects), `preg_grep`, `array_walk` (callback, array, `$arg`) and
     `str_replace` over arrays. A callback that clears its own variable destroys nothing in use. A partly built
     result is released when an element's conversion throws: `array_combine`, `array_fill_keys`, `array_column`,
     the diff/intersect family, `array_unique`, `array_splice`, `array_shift`, `preg_grep`, `preg_replace*` and
     `str_replace`. `usort`'s retried comparison result is released too. `PcreCore` frees its native match
     context, JIT stack, code and match data, and its subject slot, on every failure path.
   - **Semantics.** Named arguments reach builtins with no required parameter: `ob_start` with `chunk_size`
     alone, through `call_user_func_array`'s string keys (B1 lowers no `name:` syntax yet).
     `str_replace` converts every subject (an array is "Array" with its warning, a non-`Stringable` object
     throws). It skips an empty subject and stops converting search entries once the result is empty, as
     `php_str_replace_in_subject` does. `range()` checks its step as PHP 8.3+ does (`PHP_INT_MIN`, a negative step
     going up, a step past the span). The `TypeError` messages of `strtr` and of strict `implode` now match PHP.
     `extension_loaded()` and `phpversion()` answer true for `mbstring`; the reference's other extensions
     (`random`, `curl`, `dom`, ...) are declined, since PHP's true would send the script into functions B1 lacks.
     `mb_internal_encoding()` persists in `CoreState` and is the default for every omitted `$encoding` (Truffle PHP
     too). `MbCore`'s case mapping, `mb_ord` and `mb_chr` now honour ASCII. `is_a('Closure', 'Closure', true)` is
     true.
   - **Requests.** `freezePureData` keeps the seed's builtin settings (error_reporting, response code, JSON and
     PCRE last errors, timezone, mbstring, ini values, exception handler) and refuses open buffers. `restoreFrom`
     flushes the old request's buffers, then starts from those settings; `headers_sent()` is false again.
   - **Reported, not fixed** (found while verifying):
     - `PHP_VERSION` and `phpversion()` say 8.5.12; the reference is 8.5.13 (pre-existing, on both runtimes).
     - B1's `ob_list_handlers()` names a closure `Closure::__invoke`; PHP 8.5 says `{closure:FILE:LINE}`.
     - B1's `http_response_code()` after output returns true; PHP warns "headers already sent" and returns false.
     - Truffle PHP's `str_replace` still converts search entries for empty subjects and after the result is empty.
     - A builtin that keeps looping after a conversion throws (php-src's `array_diff` and others) can chain a
       second exception; B1 stops at the first.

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
(568 at W3-3b, 295 at W3-3a, 40 at W3-1; read from the function table `B1BuiltinRegistry` fills), the calls `PhpIrLowerer.loweredCall` covers
(`func_get_args`, `call_user_func`, `call_user_func_array`) and functions declared in the corpus (WordPress: any
file; a case: itself or a file it includes by a literal path). Calls to namespaced functions the corpus does not
declare, dynamic calls and string callbacks are not counted.

## Scan report

*Generated by `B1CoverageScanMain` (command above); headings shifted one level down.*

Generated by `pl.codeloom.php.b1.B1CoverageScanMain`. Each unit is lowered with `PhpIrLowerer.lowerB1File` (the B1 language level); a lowered unit is compiled with `B1Compiler.compileB1` into a throwaway context (hidden classes defined and verified, nothing executed). A PHP compile-time fatal error is `compile_fatal` whether `lowerB1File` raises it or `compileB1` does while declaring the unit's functions and classes (`Cannot redeclare function strlen()`). `lowerFile` (the Truffle-level subset) is counted for comparison.

Missing builtins: direct calls by name in the parse tree of every parsed unit (declined units included), resolved as PHP resolves them (the namespace and `use function` imports in effect; an unqualified call in a namespace reaches that namespace's function if the corpus declares one, else the global one), excluding the 568 builtins `B1RequestContext` registers, the calls the lowerer lowers itself (`func_get_args`, `call_user_func`, `call_user_func_array`) and functions declared by the corpus (WordPress: any file; a `.phpt` case: the case or a file it includes by a literal path). Calls to namespaced functions the corpus does not declare, dynamic calls and string callbacks are not counted.

### WordPress (`target/gate2/wordpress`)

| files | count | share |
|---|---:|---:|
| files | 2084 | |
| `lowerB1File` lowered | 1011 | 48.5% |
| `lowerB1File` unsupported | 1073 | 51.5% |
| `lowerB1File` compile_fatal | 0 | 0.0% |
| `lowerB1File` parse_error | 0 | 0.0% |
| `lowerB1File` other_error | 0 | 0.0% |
| `lowerFile` lowered (Truffle-level subset) | 109 | 5.2% |
| lowered and `compileB1` clean | 1010 | 48.5% |
| lowered, compiled, no missing builtin call | 968 | 46.4% |

#### By directory

| directory | files | lowered | unsupported | compile_fatal | parse_error | other_error |
|---|---:|---:|---:|---:|---:|---:|
| `(root)` | 17 | 3 | 14 | 0 | 0 | 0 |
| `wp-admin/` | 243 | 71 | 172 | 0 | 0 | 0 |
| `wp-content/` | 645 | 591 | 54 | 0 | 0 | 0 |
| `wp-includes/` | 1179 | 346 | 833 | 0 | 0 | 0 |

#### Top 20 first-blocker `UnsupportedIr` categories

53 categories over 1073 unsupported files; sorted by files descending, then category. A unit counts once, under the first construct the lowerer declines.

| # | category | files | % of unsupported | sample | example |
|---:|---|---:|---:|---|---|
| 1 | `AST_NAMESPACE` | 301 | 28.1% | AST_NAMESPACE@22 | `wp-includes/PHPMailer/DSNConfigurator.php` |
| 2 | `AST_CLASS(extends)` | 228 | 21.2% | AST_CLASS@21 (extends) | `wp-admin/includes/class-automatic-upgrader-skin.php` |
| 3 | `special variable $_GET` | 59 | 5.5% | special variable $_GET | `wp-admin/admin.php` |
| 4 | `AST_USE` | 43 | 4.0% | AST_USE@8 | `wp-includes/SimplePie/library/SimplePie.php` |
| 5 | `special variable $_REQUEST` | 42 | 3.9% | special variable $_REQUEST | `wp-admin/admin-ajax.php` |
| 6 | `AST_FUNC_DECL(nested)` | 37 | 3.4% | AST_FUNC_DECL@249 (nested) | `wp-admin/includes/export.php` |
| 7 | `AST_NAME(type)` | 34 | 3.2% | AST_NAME@304 (type) | `wp-includes/abilities-api.php` |
| 8 | `special variable $GLOBALS` | 34 | 3.2% | special variable $GLOBALS | `cat-probe.php` |
| 9 | `AST_CLASS(abstract)` | 29 | 2.7% | AST_CLASS@10 (abstract) | `wp-admin/includes/class-wp-privacy-requests-table.php` |
| 10 | `AST_CLASS_CONST_GROUP` | 28 | 2.6% | AST_CLASS_CONST_GROUP@29 | `wp-includes/abilities-api/class-wp-ability.php` |
| 11 | `special variable $_SERVER` | 25 | 2.3% | special variable $_SERVER | `wp-admin/edit-form-advanced.php` |
| 12 | `AST_ASSIGN(destructuring)` | 19 | 1.8% | AST_ASSIGN@64 (destructuring) | `sockets-probe.php` |
| 13 | `AST_CLASS(nested)` | 18 | 1.7% | AST_CLASS@339 (nested) | `wp-admin/includes/deprecated.php` |
| 14 | `special variable $_POST` | 17 | 1.6% | special variable $_POST | `wp-admin/authorize-application.php` |
| 15 | `AST_CAST(object)` | 15 | 1.4% | AST_CAST@46 (object) | `wp-admin/includes/class-wp-site-health-auto-updates.php` |
| 16 | `AST_PROP(dynamic name)` | 14 | 1.3% | AST_PROP@311 (dynamic name) | `wp-admin/includes/class-wp-automatic-updater.php` |
| 17 | `AST_UNARY_OP(@)` | 13 | 1.2% | AST_UNARY_OP@189 (@) | `wp-admin/includes/class-ftp.php` |
| 18 | `AST_ASSIGN_OP(??= on AST_STATIC_PROP)` | 9 | 0.8% | AST_ASSIGN_OP@83 (??= on AST_STATIC_PROP) | `wp-admin/includes/class-wp-site-health.php` |
| 19 | `AST_CLASS_CONST` | 8 | 0.7% | AST_CLASS_CONST@407 | `wp-admin/includes/schema.php` |
| 20 | `AST_CONST(default value)` | 7 | 0.7% | AST_CONST@31 (default value) | `wp-includes/bookmark.php` |

#### Top 30 missing builtins, all parsed files

229 distinct missing functions; sorted by files calling it descending, then call sites descending, then name. "lowered files": of those, how many already pass `lowerB1File`.

| # | function | files | call sites | lowered files |
|---:|---|---:|---:|---:|
| 1 | `exit()` | 177 | 414 | 36 |
| 2 | `clone()` | 60 | 154 | 1 |
| 3 | `compact()` (frame-sensitive: declined as `AST_CALL(compact)`) | 51 | 130 | 0 |
| 4 | `class_alias()` | 36 | 37 | 0 |
| 5 | `get_class()` (frame-sensitive: declined as `AST_CALL(get_class)`) | 35 | 58 | 0 |
| 6 | `trigger_error()` | 21 | 60 | 0 |
| 7 | `assert()` (frame-sensitive: declined as `AST_CALL(assert)`) | 13 | 38 | 0 |
| 8 | `func_num_args()` (frame-sensitive: declined as `AST_CALL(func_num_args)`) | 12 | 19 | 0 |
| 9 | `set_error_handler()` | 12 | 16 | 0 |
| 10 | `error_log()` | 11 | 35 | 0 |
| 11 | `restore_error_handler()` | 11 | 14 | 0 |
| 12 | `mb_convert_encoding()` | 8 | 15 | 0 |
| 13 | `fsockopen()` | 8 | 12 | 0 |
| 14 | `setcookie()` | 7 | 44 | 0 |
| 15 | `xml_parser_free()` | 7 | 9 | 1 |
| 16 | `debug_backtrace()` | 6 | 7 | 0 |
| 17 | `spl_autoload_register()` | 6 | 7 | 4 |
| 18 | `xml_parse()` | 6 | 6 | 1 |
| 19 | `xml_parser_create()` | 6 | 6 | 1 |
| 20 | `escapeshellarg()` | 5 | 25 | 0 |
| 21 | `hash_final()` | 5 | 17 | 0 |
| 22 | `hash_init()` | 5 | 17 | 0 |
| 23 | `gzinflate()` | 5 | 13 | 0 |
| 24 | `gzuncompress()` | 5 | 5 | 0 |
| 25 | `xml_get_error_code()` | 5 | 5 | 1 |
| 26 | `xml_set_element_handler()` | 5 | 5 | 1 |
| 27 | `stream_socket_client()` | 4 | 17 | 0 |
| 28 | `func_get_arg()` (frame-sensitive: declined as `AST_CALL(func_get_arg)`) | 4 | 4 | 0 |
| 29 | `gethostbyname()` | 4 | 4 | 0 |
| 30 | `iconv()` | 4 | 4 | 0 |

#### Top 14 missing builtins in lowered files

The calls that stop the 1011 files that already pass `lowerB1File` at run time (`Call to undefined function`); 14 distinct functions, same sort.

| # | function | lowered files | call sites |
|---:|---|---:|---:|
| 1 | `exit()` | 36 | 39 |
| 2 | `spl_autoload_register()` | 4 | 5 |
| 3 | `clone()` | 1 | 1 |
| 4 | `date_create()` | 1 | 1 |
| 5 | `get_defined_constants()` | 1 | 1 |
| 6 | `register_shutdown_function()` | 1 | 1 |
| 7 | `xdiff_string_diff()` | 1 | 1 |
| 8 | `xml_error_string()` | 1 | 1 |
| 9 | `xml_get_current_line_number()` | 1 | 1 |
| 10 | `xml_get_error_code()` | 1 | 1 |
| 11 | `xml_parse()` | 1 | 1 |
| 12 | `xml_parser_create()` | 1 | 1 |
| 13 | `xml_parser_free()` | 1 | 1 |
| 14 | `xml_set_element_handler()` | 1 | 1 |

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
| `lowerB1File` lowered | 2984 | 40.6% |
| `lowerB1File` unsupported | 4177 | 56.9% |
| `lowerB1File` compile_fatal | 37 | 0.5% |
| `lowerB1File` parse_error | 143 | 1.9% |
| `lowerB1File` other_error | 0 | 0.0% |
| `lowerFile` lowered (Truffle-level subset) | 634 | 8.6% |
| lowered and `compileB1` clean | 2982 | 40.6% |
| lowered, compiled, no missing builtin call | 2614 | 35.6% |

#### By suite

| suite | cases | lowered | unsupported | compile_fatal | parse_error | other_error |
|---|---:|---:|---:|---:|---:|---:|
| `Zend/tests` | 4963 | 1142 | 3649 | 37 | 135 | 0 |
| `ext/json/tests` | 78 | 58 | 20 | 0 | 0 | 0 |
| `ext/pcre/tests` | 145 | 131 | 14 | 0 | 0 | 0 |
| `ext/standard/tests` | 1891 | 1497 | 394 | 0 | 0 | 0 |
| `tests/lang` | 264 | 156 | 100 | 0 | 8 | 0 |

#### Top 20 first-blocker `UnsupportedIr` categories

189 categories over 4177 unsupported cases; sorted by cases descending, then category. A unit counts once, under the first construct the lowerer declines.

| # | category | cases | % of unsupported | sample | example |
|---:|---|---:|---:|---|---|
| 1 | `AST_CLASS(extends)` | 280 | 6.7% | AST_CLASS@10 (extends) | `Zend/tests/add_optional_by_ref_arg.php` |
| 2 | `AST_CLASS(trait)` | 259 | 6.2% | AST_CLASS@4 (trait) | `Zend/tests/abstract_implicit.php` |
| 3 | `AST_CLASS(interface)` | 223 | 5.3% | AST_CLASS@2 (interface) | `Zend/tests/bug30922.php` |
| 4 | `AST_NAMESPACE` | 221 | 5.3% | AST_NAMESPACE@2 | `Zend/tests/bug42859.php` |
| 5 | `AST_PROP_ELEM(hooks)` | 137 | 3.3% | AST_PROP_ELEM@4 (hooks) | `Zend/tests/gh18907.php` |
| 6 | `AST_UNARY_OP(@)` | 134 | 3.2% | AST_UNARY_OP@2 (@) | `Zend/tests/bug32428.php` |
| 7 | `AST_CLASS(enum)` | 133 | 3.2% | AST_CLASS@4 (enum) | `Zend/tests/attributes/allow_dynamic_properties_on_enum.php` |
| 8 | `AST_PRINT` | 117 | 2.8% | AST_PRINT@11 | `Zend/tests/assign_property_null_object.php` |
| 9 | `AST_NAME(type)` | 115 | 2.8% | AST_NAME@24 (type) | `Zend/tests/assign_obj_to_ref_inference.php` |
| 10 | `AST_CLASS_NAME` | 112 | 2.7% | AST_CLASS_NAME@19 | `Zend/tests/bug41421.php` |
| 11 | `AST_CLASS_CONST_GROUP` | 107 | 2.6% | AST_CLASS_CONST_GROUP@4 | `Zend/tests/bug35509.php` |
| 12 | `AST_CONST_DECL` | 102 | 2.4% | AST_CONST_DECL@3 | `Zend/tests/const_array_with_resource_key.php` |
| 13 | `AST_TYPE(object)` | 93 | 2.2% | AST_TYPE@5 (object) | `Zend/tests/gc_051.php` |
| 14 | `AST_CLASS(abstract)` | 83 | 2.0% | AST_CLASS@2 (abstract) | `Zend/tests/abstract-static.php` |
| 15 | `special variable $GLOBALS` | 76 | 1.8% | special variable $GLOBALS | `Zend/tests/array_add_indirect.php` |
| 16 | `AST_PARAM(promoted)` | 75 | 1.8% | AST_PARAM@5 (promoted): flags 4097 | `Zend/tests/asymmetric_visibility/cpp_no_type.php` |
| 17 | `AST_CLASS(anonymous)` | 70 | 1.7% | AST_CLASS@3 (anonymous) | `Zend/tests/bug72594.php` |
| 18 | `AST_ASSIGN(destructuring)` | 67 | 1.6% | AST_ASSIGN@4 (destructuring) | `Zend/tests/bug60169.php` |
| 19 | `AST_TYPE_UNION(type)` | 63 | 1.5% | AST_TYPE_UNION@3 (type) | `Zend/tests/gh11488.php` |
| 20 | `AST_METHOD(__call)` | 58 | 1.4% | AST_METHOD@4 (__call) | `Zend/tests/bug34260.php` |

#### Top 30 missing builtins, all parsed cases

142 distinct missing functions; sorted by cases calling it descending, then call sites descending, then name. "lowered cases": of those, how many already pass `lowerB1File`.

| # | function | cases | call sites | lowered cases |
|---:|---|---:|---:|---:|
| 1 | `set_error_handler()` | 182 | 203 | 82 |
| 2 | `get_class()` (frame-sensitive: declined as `AST_CALL(get_class)`) | 94 | 178 | 0 |
| 3 | `spl_autoload_register()` | 89 | 91 | 27 |
| 4 | `clone()` | 70 | 123 | 15 |
| 5 | `register_shutdown_function()` | 49 | 63 | 34 |
| 6 | `exit()` | 44 | 55 | 22 |
| 7 | `class_alias()` | 38 | 42 | 11 |
| 8 | `extract()` (frame-sensitive: declined as `AST_CALL(extract)`) | 33 | 78 | 0 |
| 9 | `debug_print_backtrace()` | 29 | 38 | 11 |
| 10 | `debug_backtrace()` | 26 | 33 | 7 |
| 11 | `assert()` (frame-sensitive: declined as `AST_CALL(assert)`) | 24 | 68 | 0 |
| 12 | `proc_open()` | 24 | 42 | 19 |
| 13 | `trigger_error()` | 18 | 40 | 9 |
| 14 | `get_class_methods()` | 16 | 41 | 2 |
| 15 | `debug_zval_dump()` | 15 | 47 | 8 |
| 16 | `parse_ini_file()` | 15 | 38 | 12 |
| 17 | `stream_wrapper_register()` | 15 | 15 | 4 |
| 18 | `get_class_vars()` | 13 | 34 | 3 |
| 19 | `escapeshellarg()` | 13 | 16 | 9 |
| 20 | `get_called_class()` (frame-sensitive: declined as `AST_CALL(get_called_class)`) | 13 | 14 | 0 |
| 21 | `get_defined_vars()` (frame-sensitive: declined as `AST_CALL(get_defined_vars)`) | 12 | 27 | 0 |
| 22 | `proc_close()` | 12 | 20 | 11 |
| 23 | `func_get_arg()` (frame-sensitive: declined as `AST_CALL(func_get_arg)`) | 11 | 34 | 0 |
| 24 | `zend_test_var_export()` | 11 | 19 | 1 |
| 25 | `get_declared_classes()` | 11 | 15 | 5 |
| 26 | `compact()` (frame-sensitive: declined as `AST_CALL(compact)`) | 10 | 25 | 0 |
| 27 | `register_tick_function()` | 10 | 10 | 0 |
| 28 | `func_num_args()` (frame-sensitive: declined as `AST_CALL(func_num_args)`) | 9 | 16 | 0 |
| 29 | `exec()` | 7 | 10 | 3 |
| 30 | `get_mangled_object_vars()` | 7 | 9 | 0 |

#### Top 30 missing builtins in lowered cases

The calls that stop the 2984 cases that already pass `lowerB1File` at run time (`Call to undefined function`); 96 distinct functions, same sort.

| # | function | lowered cases | call sites |
|---:|---|---:|---:|
| 1 | `set_error_handler()` | 82 | 93 |
| 2 | `register_shutdown_function()` | 34 | 47 |
| 3 | `spl_autoload_register()` | 27 | 27 |
| 4 | `exit()` | 22 | 26 |
| 5 | `proc_open()` | 19 | 30 |
| 6 | `clone()` | 15 | 30 |
| 7 | `parse_ini_file()` | 12 | 15 |
| 8 | `proc_close()` | 11 | 16 |
| 9 | `debug_print_backtrace()` | 11 | 14 |
| 10 | `class_alias()` | 11 | 12 |
| 11 | `trigger_error()` | 9 | 21 |
| 12 | `escapeshellarg()` | 9 | 12 |
| 13 | `debug_zval_dump()` | 8 | 13 |
| 14 | `debug_backtrace()` | 7 | 12 |
| 15 | `quoted_printable_decode()` | 5 | 7 |
| 16 | `usleep()` | 5 | 7 |
| 17 | `get_declared_classes()` | 5 | 6 |
| 18 | `highlight_string()` | 5 | 6 |
| 19 | `metaphone()` | 4 | 13 |
| 20 | `quoted_printable_encode()` | 4 | 10 |
| 21 | `putenv()` | 4 | 9 |
| 22 | `phpinfo()` | 4 | 6 |
| 23 | `proc_get_status()` | 4 | 6 |
| 24 | `restore_error_handler()` | 4 | 5 |
| 25 | `test()` | 4 | 5 |
| 26 | `stream_wrapper_register()` | 4 | 4 |
| 27 | `json_validate()` | 3 | 17 |
| 28 | `convert_uudecode()` | 3 | 8 |
| 29 | `get_extension_funcs()` | 3 | 8 |
| 30 | `gc_status()` | 3 | 6 |

#### Internal errors

- `compileB1`: ext/standard/tests/array/max_variation1.php: java.lang.IllegalStateException: B1-09 constant pool too large in pl/codeloom/php/b1/Compiled0 (3963 > 2000) at pl.codeloom.php.b1.B1Lint.requireClean(B1Lint.java:322) at pl.codeloom.php.b1.B1Compiler.link(B1Compiler.java:181) at pl.codeloom.php.b1.B1Compiler.compile(B1Compiler.java:138)
- `compileB1`: ext/standard/tests/array/min_variation1.php: java.lang.IllegalStateException: B1-09 constant pool too large in pl/codeloom/php/b1/Compiled0 (3963 > 2000) at pl.codeloom.php.b1.B1Lint.requireClean(B1Lint.java:322) at pl.codeloom.php.b1.B1Compiler.link(B1Compiler.java:181) at pl.codeloom.php.b1.B1Compiler.compile(B1Compiler.java:138)

