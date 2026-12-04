# B1 ecosystem coverage (W4-0)

Pareto scan of WordPress core, WooCommerce, and Laravel at the B1 language level. No Java sources were changed. Scanner: `pl.codeloom.php.b1.B1CoverageScanMain` on the existing `target/classes` (newer than every file under `src/main/java`; nothing rebuilt), Temurin 25.0.4, `-Xmx2g` (`-Xmx3g` for the full Laravel tree), `-XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler`. Each run used `--top-ir=30 --top-builtins=50`. `B1RequestContext` registered **590** builtins. Repo HEAD `03e92b70`.

Raw reports:

- `target/w4-scan/scan-wordpress.md`
- `target/w4-scan/scan-woocommerce.md`
- `target/w4-scan/scan-laravel-framework.md`
- `target/w4-scan/scan-laravel-full.md`

A unit counts once, under the first `UnsupportedIr` the lowerer declines. **Total** in the tables below is WordPress + WooCommerce + the full Laravel tree. Laravel framework `src` is inside that tree, so its column is shown and is not added again. A zero in an IR or builtin cell means the name was outside that corpus's reported top 30 categories or top 50 functions. WordPress has only 24 `UnsupportedIr` categories, so its IR column is complete.

## Corpus summary

| Corpus | Version | PHP files | Lowered | Compiled clean | Ready (no missing builtin) | Parse errors | Compile fatals | Other errors |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| WordPress core (`target/gate2/wordpress`) | 7.2-beta1-64680 | 2,084 | 1,883 (90.4%) | 1,878 (90.1%) | 1,770 (84.9%) | 0 | 0 | 0 |
| WooCommerce (`target/w4-scan/woocommerce`) | 11.2.1 | 3,664 | 3,434 (93.7%) | 3,418 (93.3%) | 1,448 (39.5%) | 0 | 0 | 0 |
| Laravel framework (`vendor/laravel/framework/src`) | laravel/framework v13.45.0 | 1,761 | 1,092 (62.0%) | 1,092 (62.0%) | 1,059 (60.1%) | 0 | 0 | 0 |
| Laravel full app + `vendor/` | laravel/laravel v13.11.0, framework v13.45.0 | 8,354 | 5,774 (69.1%) | 5,766 (69.0%) | 5,538 (66.3%) | 0 | 0 | 0 |

`lowered` is `PhpIrLowerer.lowerB1File`. Compiled clean is `B1Compiler.compileB1` with the JVM verifying the hidden classes and nothing executed. Ready is lowered, compiled, and no direct call to a function absent from the 590 registered builtins and absent from the corpus.

Five WordPress files, 16 WooCommerce files, and 8 files in the full Laravel tree lowered and then failed `compileB1` with **B1-09** (constant pool larger than 2,000). Framework `src` had none. Those are the whole gap between the lowered and compiled columns. They are data tables (`wp-includes` ID3/SimplePie, icon library, `default-filters.php`, WooCommerce `i18n/*.php`, Composer classmaps), not PHP compile fatals.

WooCommerce's 39.5% ready figure counts WordPress plugin APIs the WooCommerce tree does not declare (`__`, `apply_filters`, `get_option`, `esc_html`, `add_action`, and the rest of that list) as missing builtins. The language-level number for WooCommerce is **93.7% lowered** and **93.3% compiled**. Those calls resolve when WooCommerce is loaded with WordPress. Rescan WooCommerce as part of the WordPress tree before treating them as B1 gaps.

Laravel full is the `composer create-project` tree (`composer:2`, `--no-interaction --no-scripts --prefer-dist`, dev dependencies included: PHPUnit, Faker, Collision, Pint, Pail, Pao, Mockery). `tests/` was left in: about 165 PHP files sit under a tests path, small beside 8,354, so the scan is the whole tree. Framework `src` is the separate 1,761-file scan.

`https://github.com/laravel/laravel-framework-benchmarking-2026` clones. It is at `target/w4-scan/laravel-bench-2026`, commit `820bd6c` (`Add the Laravel Go benchmark app`). It was not scanned. Its `laravel-php/` app is Laravel 13 on FrankenPHP/Octane and is the tree to benchmark after coverage.

## Unified top 25 `UnsupportedIr`

| Rank | `UnsupportedIr` category | WordPress files | WooCommerce files | Laravel framework files | Laravel full files | Total |
|---:|---|---:|---:|---:|---:|---:|
| 1 | `AST_CLASS(readonly)` | 0 | 0 | 0 | 571 | 571 |
| 2 | `AST_CLASS(attributes)` | 0 | 4 | 199 | 340 | 344 |
| 3 | `AST_UNPACK` | 23 | 33 | 80 | 154 | 210 |
| 4 | `AST_MATCH` | 0 | 0 | 49 | 163 | 163 |
| 5 | `AST_METHOD_CALL(dynamic method)` | 7 | 66 | 55 | 73 | 146 |
| 6 | `AST_PROP_GROUP(readonly)` | 0 | 0 | 2 | 140 | 140 |
| 7 | `AST_CONST(engine constant)` | 37 | 29 | 0 | 52 | 118 |
| 8 | `AST_PARAM(promoted)` | 0 | 0 | 9 | 109 | 109 |
| 9 | `AST_CALL(assert)` | 6 | 0 | 0 | 84 | 90 |
| 10 | `AST_PARAM(attributes)` | 17 | 0 | 22 | 71 | 88 |
| 11 | `AST_METHOD(attributes)` | 0 | 0 | 22 | 86 | 86 |
| 12 | `AST_ASSIGN(result used, to AST_PROP)` | 5 | 9 | 19 | 66 | 80 |
| 13 | `AST_NAMED_ARG` | 0 | 0 | 50 | 79 | 79 |
| 14 | `AST_CALLABLE_CONVERT` | 0 | 0 | 34 | 75 | 75 |
| 15 | `AST_ASSIGN_OP(??= on AST_VAR)` | 2 | 5 | 26 | 61 | 68 |
| 16 | `AST_ASSIGN(result used, to AST_DIM)` | 3 | 14 | 20 | 41 | 58 |
| 17 | `AST_NULLSAFE_METHOD_CALL` | 0 | 0 | 20 | 50 | 50 |
| 18 | `AST_PARAM(typed variadic)` | 3 | 0 | 0 | 47 | 50 |
| 19 | `AST_CLASS(enum)` | 0 | 0 | 6 | 46 | 46 |
| 20 | `AST_CALL(compact)` | 30 | 15 | 1 | 0 | 45 |
| 21 | `AST_BINARY_OP(<=>)` | 4 | 21 | 0 | 15 | 40 |
| 22 | `AST_CALL(func_num_args)` | 8 | 7 | 5 | 16 | 31 |
| 23 | `AST_ASSIGN_OP(??= on AST_STATIC_PROP)` | 12 | 0 | 5 | 18 | 30 |
| 24 | `AST_ASSIGN_OP(??= on AST_PROP)` | 1 | 0 | 6 | 26 | 27 |
| 25 | `AST_THROW` | 0 | 0 | 12 | 27 | 27 |

`readonly` is a Laravel vendor/app blocker (571 files) and is absent from framework `src`. Attributes are the largest Illuminate blocker (199 files on `AST_CLASS(attributes)` alone) and also 17 WordPress files with parameter attributes. Unpack, dynamic method calls, engine constants, and `compact` are the categories that move WordPress and WooCommerce.

## Unified top 40 missing builtins

The scanner's missing-function list is every direct call whose resolved name is not a registered builtin and not declared anywhere in **that** corpus. Ranked by the same Total as above, the top 40 are WordPress functions called from WooCommerce.

| Rank | Builtin | WP files | WooCommerce files | Laravel framework files | Laravel full files | Total |
|---:|---|---:|---:|---:|---:|---:|
| 1 | `__()` | 0 | 1,040 | 0 | 0 | 1,040 |
| 2 | `apply_filters()` | 0 | 768 | 0 | 0 | 768 |
| 3 | `get_option()` | 0 | 510 | 0 | 0 | 510 |
| 4 | `esc_html()` | 0 | 464 | 0 | 0 | 464 |
| 5 | `add_action()` | 0 | 449 | 0 | 0 | 449 |
| 6 | `do_action()` | 0 | 418 | 0 | 0 | 418 |
| 7 | `esc_html__()` | 0 | 355 | 0 | 0 | 355 |
| 8 | `esc_url()` | 0 | 350 | 0 | 0 | 350 |
| 9 | `esc_attr()` | 0 | 337 | 0 | 0 | 337 |
| 10 | `add_filter()` | 0 | 331 | 0 | 0 | 331 |
| 11 | `absint()` | 0 | 317 | 0 | 0 | 317 |
| 12 | `is_wp_error()` | 0 | 317 | 0 | 0 | 317 |
| 13 | `wp_kses_post()` | 0 | 241 | 0 | 0 | 241 |
| 14 | `wp_unslash()` | 0 | 240 | 0 | 0 | 240 |
| 15 | `clone()` | 60 | 0 | 32 | 153 | 213 |
| 16 | `assert()` | 13 | 0 | 0 | 191 | 204 |
| 17 | `esc_html_e()` | 0 | 199 | 0 | 0 | 199 |
| 18 | `add_query_arg()` | 0 | 193 | 0 | 0 | 193 |
| 19 | `current_user_can()` | 0 | 167 | 0 | 0 | 167 |
| 20 | `admin_url()` | 0 | 159 | 0 | 0 | 159 |
| 21 | `rest_ensure_response()` | 0 | 158 | 0 | 0 | 158 |
| 22 | `sanitize_text_field()` | 0 | 154 | 0 | 0 | 154 |
| 23 | `wp_json_encode()` | 0 | 147 | 0 | 0 | 147 |
| 24 | `register_rest_route()` | 0 | 142 | 0 | 0 | 142 |
| 25 | `update_option()` | 0 | 138 | 0 | 0 | 138 |
| 26 | `filter_var()` | 3 | 62 | 15 | 61 | 126 |
| 27 | `wp_parse_args()` | 0 | 125 | 0 | 0 | 125 |
| 28 | `get_current_user_id()` | 0 | 113 | 0 | 0 | 113 |
| 29 | `_x()` | 0 | 98 | 0 | 0 | 98 |
| 30 | `remove_filter()` | 0 | 93 | 0 | 0 | 93 |
| 31 | `esc_url_raw()` | 0 | 91 | 0 | 0 | 91 |
| 32 | `esc_attr_e()` | 0 | 90 | 0 | 0 | 90 |
| 33 | `sanitize_title()` | 0 | 89 | 0 | 0 | 89 |
| 34 | `wp_strip_all_tags()` | 0 | 89 | 0 | 0 | 89 |
| 35 | `is_admin()` | 0 | 87 | 0 | 0 | 87 |
| 36 | `rest_authorization_required_code()` | 0 | 84 | 0 | 0 | 84 |
| 37 | `get_transient()` | 0 | 83 | 0 | 0 | 83 |
| 38 | `get_post()` | 0 | 82 | 0 | 0 | 82 |
| 39 | `rest_url()` | 0 | 82 | 0 | 0 | 82 |
| 40 | `set_transient()` | 0 | 76 | 0 | 0 | 76 |

Names with a non-zero count in WordPress core or in the full Laravel tree are the B1 gaps. Ranked by WordPress files + Laravel full files (WooCommerce shown, not used as the sort key):

| Rank | Builtin | WP files | WooCommerce files | Laravel framework files | Laravel full files | Total |
|---:|---|---:|---:|---:|---:|---:|
| 1 | `clone()` | 60 | 0 | 32 | 153 | 213 |
| 2 | `assert()` | 13 | 0 | 0 | 191 | 204 |
| 3 | `filter_var()` | 3 | 62 | 15 | 61 | 126 |
| 4 | `class_alias()` | 36 | 0 | 1 | 25 | 61 |
| 5 | `compact()` | 51 | 0 | 3 | 8 | 59 |
| 6 | `func_num_args()` | 12 | 0 | 15 | 36 | 48 |
| 7 | `debug_backtrace()` | 6 | 0 | 10 | 28 | 34 |
| 8 | `usleep()` | 0 | 0 | 5 | 23 | 23 |
| 9 | `shell_exec()` | 3 | 0 | 0 | 19 | 22 |
| 10 | `token_get_all()` | 0 | 0 | 2 | 21 | 21 |
| 11 | `escapeshellarg()` | 5 | 0 | 2 | 14 | 19 |
| 12 | `error_log()` | 11 | 0 | 1 | 5 | 16 |
| 13 | `get_defined_constants()` | 0 | 0 | 0 | 16 | 16 |
| 14 | `getmypid()` | 0 | 0 | 0 | 16 | 16 |
| 15 | `proc_close()` | 0 | 0 | 0 | 16 | 16 |
| 16 | `proc_open()` | 0 | 0 | 0 | 16 | 16 |
| 17 | `stream_select()` | 0 | 0 | 0 | 16 | 16 |
| 18 | `pcntl_signal()` | 0 | 0 | 3 | 14 | 14 |
| 19 | `service()` | 0 | 0 | 0 | 14 | 14 |
| 20 | `stream_isatty()` | 0 | 0 | 0 | 14 | 14 |
| 21 | `func_get_arg()` | 4 | 0 | 0 | 9 | 13 |
| 22 | `extract()` | 0 | 0 | 3 | 11 | 11 |
| 23 | `iconv()` | 4 | 0 | 0 | 7 | 11 |
| 24 | `libxml_use_internal_errors()` | 2 | 0 | 0 | 9 | 11 |
| 25 | `pcntl_async_signals()` | 0 | 0 | 2 | 11 | 11 |
| 26 | `session_create_id()` | 0 | 0 | 6 | 11 | 11 |
| 27 | `umask()` | 3 | 0 | 2 | 8 | 11 |
| 28 | `get_declared_classes()` | 0 | 0 | 0 | 10 | 10 |
| 29 | `sleep()` | 3 | 0 | 3 | 7 | 10 |
| 30 | `putenv()` | 0 | 0 | 2 | 9 | 9 |
| 31 | `restore_exception_handler()` | 0 | 0 | 0 | 9 | 9 |
| 32 | `fsockopen()` | 8 | 0 | 0 | 0 | 8 |
| 33 | `gethostname()` | 0 | 0 | 0 | 8 | 8 |
| 34 | `libxml_clear_errors()` | 0 | 0 | 0 | 8 | 8 |
| 35 | `mb_convert_encoding()` | 8 | 0 | 4 | 0 | 8 |
| 36 | `param()` | 0 | 0 | 0 | 8 | 8 |
| 37 | `get_declared_interfaces()` | 0 | 0 | 0 | 7 | 7 |
| 38 | `get_declared_traits()` | 0 | 0 | 0 | 7 | 7 |
| 39 | `pcntl_signal_get_handler()` | 0 | 0 | 0 | 7 | 7 |
| 40 | `posix_kill()` | 0 | 0 | 0 | 7 | 7 |

`assert`, `compact`, and `func_num_args` are also first-blocker IR categories, so most of those files never reach "lowered". `clone` is the opposite: 41 WordPress files and 60 Laravel-full files that already lower still call it, which is the largest ready-gap on code the lowerer already accepts. WooCommerce's `compact` first-blocker count is 15 files; that name sits outside WooCommerce's top-50 builtin list because WordPress API names fill it, so the builtin cell above is 0.

`service()`, `param()`, and `abstract_arg()` in the Laravel-full column are package helpers the full tree's top 50 still reports, not PHP internals. `dump` and `dd` show up on the framework-src scan (10 and 6 files) and drop out of the full tree because Symfony's var-dumper declares them.

## Top missing internal classes and extensions

Regex over the three trees WordPress, WooCommerce, and `laravel/framework/src` (not the full vendor tree). A file counts once per group. Classes match a bare name (`DateTime` does not match `DateTimeImmutable`). Functions match a call (`name` followed by `(`). Comments and strings count. This does not know whether B1 already exposes the class.

| Group | WordPress files | WooCommerce files | Laravel framework files | Total |
|---|---:|---:|---:|---:|
| `DateTime` / `DateTimeImmutable` / `DateTimeZone` / `DateInterval` / `DatePeriod` | 15 | 93 | 10 | 118 |
| `filter_*` | 4 | 71 | 15 | 90 |
| `hash_*` | 28 | 34 | 19 | 81 |
| `Reflection*` | 3 | 1 | 65 | 69 |
| SPL (`ArrayObject`, `ArrayIterator`, `SplFileInfo`, `SplObjectStorage`, iterators) | 12 | 6 | 27 | 45 |
| DOM / SimpleXML | 16 | 14 | 0 | 30 |
| `ctype_*` | 9 | 17 | 2 | 28 |
| PDO | 2 | 0 | 23 | 25 |
| gd / `getimagesize` | 10 | 1 | 4 | 15 |
| `iconv` | 5 | 4 | 0 | 9 |
| zlib / `gz*` | 7 | 2 | 0 | 9 |
| openssl | 5 | 1 | 1 | 7 |
| fileinfo / `finfo` | 3 | 1 | 3 | 7 |
| exif | 4 | 0 | 0 | 4 |
| Intl | 0 | 1 | 2 | 3 |
| bcmath | 0 | 2 | 0 | 2 |

Highest single symbols: `DateTime` 103 files (10 / 89 / 4), `filter_var` 81 (4 / 62 / 15), `hash_equals` 60 (20 / 28 / 12), `ReflectionClass` 50 (2 / 0 / 48), `DateTimeZone` 35 (11 / 20 / 4), `hash_hmac` 29 (6 / 12 / 11), `DOMDocument` 24 (12 / 12 / 0), `PDO` 22 (2 / 0 / 20), `ReflectionFunction` 17, `ReflectionMethod` 17, `ArrayIterator` 17.

WordPress and WooCommerce are light on `Reflection` and PDO. Illuminate is the opposite: 65 files mention a `Reflection*` class and 23 mention PDO. DateTime, `filter_var`, and `hash_*` are the cross-ecosystem class/extension hits. Intl, bcmath, and exif are rare.

## Recommended W4 stage ordering

Order is first-blocker files across WordPress + WooCommerce + Laravel full, with one language feature per stage. Framework-src counts decide what unblocks Illuminate rather than only its dependencies. Categories in one stage are not additive: a file has one first blocker.

1. **`readonly` classes and properties** (`AST_CLASS(readonly)` 571, `AST_PROP_GROUP(readonly)` 140, all in the full Laravel tree). Largest bucket. Framework `src` is almost clear of it (2 property files). This is Symfony and the other vendor packages Laravel boots, plus app code.
2. **Attributes** on classes, methods, and parameters (344 / 86 / 88 disjoint). The Illuminate stage: 199 + 22 + 22 framework-src files, and 17 WordPress files with parameter attributes. Do this before `readonly` if the goal is `framework/src` ahead of vendor.
3. **Argument unpacking** (`AST_UNPACK`, 210). In all three products: WordPress 23, WooCommerce 33, framework `src` 80, full tree 154.
4. **`match`** (163 full, 49 framework). Laravel only.
5. **Dynamic method calls** (146). WooCommerce's largest IR blocker (66), framework 55, WordPress 7.
6. **Engine constants** (118). WordPress's largest IR blocker (37: `STREAM_CRYPTO_METHOD_TLS_CLIENT` and the same family), WooCommerce 29, Laravel full 52.
7. **Promoted constructor parameters** (109 full, 9 framework).
8. **`assert()`** as a declined call (90 first-blocker files) and as a missing builtin (191 Laravel-full files, 13 WordPress). One stage.
9. **Named arguments** (79 full, 50 framework).
10. **First-class callables** (`AST_CALLABLE_CONVERT`, 75 full, 34 framework).
11. **Assignment used as a value** (to a property 80, to a dim 58). Present in WordPress, WooCommerce, and Laravel.
12. **Nullsafe method calls** (50 full, 20 framework).
13. **`??=`** on variables, properties, and static properties (68 + 27 + 30, plus a handful of dim forms that sit just outside the top 25). WordPress static-prop `??=` is 12 files on its own.
14. **`compact()`** (45 first-blocker files: WordPress 30, WooCommerce 15). Also a missing builtin on 51 WordPress files, and the lowerer declines the call, so the lowered count is 0. Small, and it is WordPress's second blocker.
15. **Spaceship `<=>`** (40). WooCommerce 21, Laravel full 15, WordPress 4.
16. **Enums** (46 full, 6 framework).
17. **`clone`** as a builtin. It does not block lowering. It is the widest ready-gap on files that already lower (41 WordPress, 60 Laravel full; 213 files name it).
18. **`filter_var` / filter extension** (126 files in the builtin table; the regex pass sees the filter group on 4 / 71 / 15 files). Cross-ecosystem, heaviest in WooCommerce.
19. **`func_num_args` / `func_get_arg`** (31 first-blocker files, and 48 / 13 in the builtin table).
20. **`class_alias`** (61 files; 22 WordPress files already lower and still call it).
21. **Process, pcntl, and stream select** (`proc_open`, `shell_exec`, `pcntl_signal`, `stream_select`, `posix_kill`). Laravel-full and dev tooling. Not on the WordPress boot path.
22. **B1-09 constant pool over 2,000.** 5 WordPress + 16 WooCommerce + 8 Laravel-full files. Needed for compile-clean on those units. The WooCommerce `i18n` tables and the Composer classmaps are the large ones.
23. **Internal classes, after the syntax stages, in file-hit order:** `DateTime*` (118 files, WooCommerce 93), `hash_*` (81), `Reflection*` (69, almost all Illuminate), SPL (45), DOM/SimpleXML (30, WordPress and WooCommerce), `ctype_*` (28), PDO (25, almost all Illuminate), then gd, iconv, zlib, openssl, fileinfo. Intl, bcmath, and exif can wait.

WordPress is already at 90.4% lowered and 84.9% ready. The WordPress-shaped stages are 6, 14, 17, 20, and the attribute parameters inside stage 2, then `clone` / `class_alias` / `error_log` / `fsockopen` / `setcookie` / the xml-parser group. WooCommerce's language gap is stages 3, 5, 6, 14, and 15; its ready percentage moves when the scan includes WordPress, not when those plugin APIs are reimplemented. Laravel's language gap is stages 1 through 4 and 7 through 10, then `Reflection*` and PDO.
