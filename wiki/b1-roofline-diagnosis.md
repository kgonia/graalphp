# W5-11 Hardware Roofline, 3-Way JFR & Conformance Diagnosis (2026-12-08/09)

This document records the quantitative diagnosis of **B1** (`.php → .class` on JDK 28-ea+20 with `--enable-preview` for JEP 543 `StructuredTaskScope`, NOT Valhalla value classes) against **PHP-FPM 8.5.13 + OPcache + 64M Tracing JIT**, **FrankenPHP (PHP 8.5 worker mode)**, and **`php-truffle` (GraalVM 25.4.4.1.1)** across **Laravel 13**, **WordPress (`wp-k8`)**, **WooCommerce 11.2.1**, and original PHP test suites.

---

## 1. Executive Verdict: How Much Headroom Is Left on the JVM?

**The JVM and HotSpot C2 are NOT the bottleneck — B1 already executes instructions more efficiently than both PHP-FPM and FrankenPHP.**

- **IPC:** B1 reaches **`1.78`** (`mix2`) / **`1.59`** (`mix3`) / **`1.20`** (WP) vs PHP-FPM **`1.29` / `1.15` / `0.95`** and FrankenPHP **`1.43` / `1.32`**.
- **Retiring:** B1 retires **`50.2%`** (`mix2`) / **`44.0%`** (`mix3`) of CPU pipeline slots vs PHP-FPM `39.0%` / `33.9%` and FrankenPHP `43.8%` / `40.1%`.
- **Branch-miss rate:** B1 is lowest across the board (`0.46%` `mix2`, `0.80%` `mix3` vs FrankenPHP `0.65%`/`1.15%`, PHP-FPM `1.12%`/`1.86%`).
- **Backend / Memory stalls:** B1 is only **`6–8%`** vs PHP-FPM `16–22%` and FrankenPHP `15–20%`.
- **CodeCache & C2 health:** `51 / 256 MB` used (peak `75 MB`), `full_count=0`, compiler queues empty, `16,702` compiles, only **`1` invalidation** — zero deopt storm or CodeCache pressure.

**The entire performance gap to PHP-FPM and FrankenPHP comes from exactly two compiler/runtime factors:**
1. **Instruction count (`Minst/req`):** B1 executes **`1.55–2.68×` more CPU instructions per request** than PHP/FrankenPHP (`106.0M vs 49.8M` on `mix2`, `46.5M vs 22.3M` on `mix3`, `530M vs 198M` on WP `GET /`).
2. **Frontend / L1i cache pressure (`Frontend Bound = 37–45%`):** B1 suffers **`29.7–38.4` L1i misses per 1,000 instructions** vs PHP-FPM's `13.8–26.0` (`~10.6k` compiled methods, `51 MB` active code).

### Arithmetic Headroom Projection (holding B1's measured IPC constant)

| Workload | Current B1 (`exp016`) | PHP-FPM 8.5 | FrankenPHP | B1 if `Minst/req` = PHP-FPM | B1 if `Minst/req` = FrankenPHP |
|---|---:|---:|---:|---:|---:|
| Laravel `mix2` (`/chirps`) | **260.5 req/s** (`106.0M` inst) | 359.1 (`56.7M`) | 452.1 (`49.8M`) | **~486 req/s** (`+35%` vs FPM) | **~554 req/s** (`+22%` vs Franken) |
| Laravel `mix3` | **528.5 req/s** (`46.5M` inst) | 594.7 (`29.9M`) | 915.4 (`22.3M`) | **~819 req/s** (`+38%` vs FPM) | **~1,099 req/s** (`+20%` vs Franken) |
| WordPress `GET /` (`freeze`) | **36.6 req/s** (`530M` inst) | 76.4 (`198M`) | — | **~98 req/s** (`+28%` vs FPM) | — |

- Closing **just ~12–15%** of `Minst/req` on Laravel `mix3` (`46.5M → ~40M`) beats PHP-FPM (`595 req/s`).
- Closing **half** the instruction gap to FrankenPHP projects to `~656 req/s` on `mix3` and `~57 req/s` on WordPress `GET /`.

---

## 2. Hardware Roofline Measurements (`perf stat -C 0-3`)

**Environment:** Intel Core Ultra 5 135U (server pinned to CPUs `0–3` = **2 physical P-cores × 2 SMT threads**, MariaDB `4–7`, k6 `8–11`), `powerprofilesctl = balanced`, `kernel.perf_event_paranoid = 0`, 4 workers / 16 VU, 30 s steady-state windows (`ev` pass for hardware events, `td` pass for Intel TMA Level 1 `--topdown`). Oracle parity: Laravel `0/207` diffs on all 3 engines; WordPress `0/5` cold diffs.

### 2.1 Laravel 13 — `mix2` (`/api/v1/chirps`)

| Metric | B1 `exp016` (JDK 28 J28A) | PHP-FPM 8.5 + JIT | FrankenPHP (4w) |
|---|---:|---:|---:|
| req/s (`ev` / `td` pass) | 260.5 / 266.6 | 359.1 | 452.1 |
| Mcycles / req | 59.5 | 43.9 | 34.8 |
| **Minst / req** | **106.0** (`1.87×` FPM / `2.13×` Franken) | 56.7 | 49.8 |
| **IPC** | **1.78** | 1.29 | 1.43 |
| Branch-miss % | **0.46%** | 1.12% | 0.65% |
| **L1i-miss MPKI** | **31.4** | 15.5 | 21.9 |
| L1d-miss MPKI | 8.5 | 8.5 | 9.4 |
| LLC-miss MPKI (/req) | 0.09 (9.6k) | 0.13 (7.1k) | 0.04 (1.9k) |
| iTLB / dTLB misses / req | **3.6k / 2.6k** | 10.1k / 17.1k | 6.8k / 9.9k |
| TMA: FE / BadSpec / **Retiring** / BE (%) | **37.2** / 5.5 / **50.2** / 7.1 | 29.1 / 9.8 / 39.0 / 22.1 | 28.7 / 7.8 / 43.8 / 19.7 |

### 2.2 Laravel 13 — `mix3` (`50% /chirp_N, 40% /chirps, 10% /up`)

| Metric | B1 `exp016` (JDK 28 J28A) | PHP-FPM 8.5 + JIT | FrankenPHP (4w) |
|---|---:|---:|---:|
| req/s (`ev` / `td` pass) | 528.5 / 541.8 | 594.7 | 915.4 |
| Mcycles / req | 29.3 | 25.9 | 17.0 |
| **Minst / req** | **46.5** (`1.55×` FPM / `2.08×` Franken) | 29.9 | 22.3 |
| **IPC** | **1.59** | 1.15 | 1.32 |
| Branch-miss % | **0.80%** | 1.86% | 1.15% |
| **L1i-miss MPKI** | **38.4** | 26.0 | 29.9 |
| L1d-miss MPKI | 9.2 | 11.5 | 11.1 |
| LLC-miss MPKI | 0.13 | 0.30 | 0.06 |
| iTLB / dTLB misses / req | **1.8k / 1.6k** | 8.2k / 14.1k | 5.0k / 7.5k |
| TMA: FE / BadSpec / **Retiring** / BE (%) | **42.2** / 7.4 / **44.0** / 6.4 | 36.5 / 12.8 / 33.9 / 16.8 | 35.0 / 9.7 / 40.1 / 15.2 |
| Peak cgroup memory | 889 MiB | 65 MiB | 135 MiB |

### 2.3 WordPress (`wp-k8`, `GET /`, 16 VU, 4 workers)

| Metric | B1 `exp016` `--mode=freeze` (steady) | PHP-FPM 8.5 + JIT |
|---|---:|---:|
| req/s (`ev` / `td` pass) | 36.6 / 35.2 | 76.4 |
| Mcycles / req | 442 | 208 |
| **Minst / req** | **530** (`2.68×` FPM) | 198 |
| **IPC** | **1.20** | 0.95 |
| Branch-miss % | **2.24%** | 3.47% |
| **L1i-miss MPKI** | **29.7** | 13.8 |
| L1d-miss MPKI | **6.1** | 11.3 |
| LLC-miss MPKI (/req) | 0.24 (127k) | 0.13 (25.7k) |
| iTLB / dTLB misses / req | **20k / 24k** | 61k / 131k |
| TMA: FE / BadSpec / **Retiring** / BE (%) | **44.7** / 13.5 / **33.8** / 8.0 | 35.9 / 18.8 / 29.2 / 16.1 |
| Peak cgroup memory | 994–1,206 MiB | 92 MiB |

*Note on WP workload:* `wp.js` benchmarks `GET /` only (`76.4` FPM vs `36.6` B1 freeze); on the 6-URL WP mix measured earlier, PHP-FPM was `111.8 req/s`, B1 `--mode=fpm` `26.8 req/s`, and B1 `--mode=freeze` (`exp016`) **`44.49 req/s`** (`+66%` over `--mode=fpm`).

---

## 3. Cross-Framework Live HTTP Matrix & 3-Way JFR Profile

### 3.1 Live HTTP Summary (`work-laptop`, `balanced`, 4 workers, 16 VU)

| Application | PHP-FPM 8.5 + JIT | **B1 (`exp016` / `708061f7`)** | **`php-truffle` (`dd03ab0f`)** |
|---|---:|---:|---:|
| **Laravel 13 (`mix3`)** | 594.5 req/s (`mix1` 886.5) | **518.1 req/s** (`mix1` **1,685 = 1.90× FPM**, `0/207` diffs) | 12.5 req/s (`204/207` exact; `/up` 500) |
| **WordPress (6-URL mix)** | 111.8 req/s (1-VU 28.2 ms) | **44.49 req/s** (`freeze`, `0/7` cold diffs) / 26.8 (`fpm`) | 16.3 req/s (`3/7` minor `<style>` head diff) |
| **WooCommerce 11.2.1 (`woo-load.js`)** | 34.45 req/s (1-VU 74.1 ms) | **11.53 req/s** (`freeze`, `gcRoots=0`, 0 k6 err) / 6.92 (`fpm`) | 5.11 req/s (`0` fatals, `3/10` minor head diff) |

### 3.2 3-Way JFR Breakdown on B1

| JFR Metric | Laravel 13 (`exp010`) | WordPress (`--mode=freeze`, `exp016`) | WordPress (`--mode=fpm`) | WooCommerce (`--mode=fpm`, pre-GC fix) |
|---|---:|---:|---:|---:|
| **Allocation / req** | **2.33 MB/req** | **~32 MB/req** | ~30 MB/req | ~68 MB/req |
| **Allocation rate** | ~1.24 GB/s | ~1.08 GB/s | ~0.86 GB/s | ~0.54 GB/s |
| **GC pause (% wall)** | 0.44% | 1.3% (143 young / 30 s) | 1.5% | 10.4% (dropped after `77fdee56`) |
| **PDO/JDBC + HTTP CPU** | ~0.7% | ~1.3% | ~1.3% | ~1.2% |
| **Top leaf CPU spine** | `forwardFixed` 6.0%, `String.equals` 3.1%, `B1ArgCollector` 2.3%, `ListItr.next` 1.5% | `forwardPackedTarget` 5.1%, `boxLong` 4.6%, `forwardFixed` 4.5%, `retain`/`release` ~11%, `unboxRef` 2.1% | `forwardPackedTarget` 6.8%, `forwardFixed` 5.7%, `boxLong` 4.0%, `retain`/`release` ~7.3% | `forwardPackedTarget` 7.2%, `forwardFixed` 6.1%, `boxLong` 4.1%, `retain`/`release` ~6.3% |

**Key JFR findings:**
1. **Shared engine spine across ALL 3 frameworks:** The profile is flat — top 15 leaves are ~36% of CPU, dominated by **dynamic callback forwarding** (`forwardPackedTarget` / `forwardFixed`, ~48–57% inclusive), **reference-counting bookkeeping** (`B1Object.retain`, `releaseOther`, `B1Frame.releaseOwned`, `unwindOwned`, ~11% leaf), and **boxing/array-string churn** (`boxLong`, `B1Array.unboxRef`, `B1Bytes.equals`/concat, `B1Array.grow`/COW).
2. **Empirical Allocation Ceiling:** Across workloads, steady throughput tracks `~1.1–1.25 GB/s ÷ MB/req` (`1,239 / 2.33 = 532 req/s` Laravel; `1,080 / 32 = 33.8 req/s` WP `GET /`).
3. **Bootstrap Freeze (`--mode=freeze`)** eliminates `24–30%` CPU spent in per-request `B1Compiler.loadReal`/`include` on WordPress & WooCommerce, yielding **`+63–67%`** throughput immediately (`26.8 → 44.5 req/s` WP; `6.92 → 11.53 req/s` Woo).

---

## 4. JDK 28 Leyden AOT Cache Evaluation (`b1-exp016-mr.jar`)

Two-step Leyden AOT (`-XX:AOTMode=record` → `-XX:AOTMode=create` → `-XX:AOTCache=...`) works cleanly with `--enable-preview` (`0/207` diffs, 3,562 classes loaded from shared archive vs 1,462 plain; ~45 MiB cache built in 1.5 s):

| Workload (`balanced`, 4w) | Metric | Plain JDK 28 | Leyden AOT Cache | Delta |
|---|---|---:|---:|---:|
| Laravel 13 (ABBA) | Startup / ready | 4,112 ms | **3,331 ms** | **-19.0%** |
| Laravel 13 (ABBA) | `mix3` / `mix2` / `mix1` | 514.9 / 258.1 / 1,674.5 | 494.7 / 247.2 / 1,578.9 | **-3.9% / -4.2% / -5.7%** |
| Laravel 13 (ABBA) | Peak cgroup RAM | 856 MiB | **829 MiB** | **-3.2%** |
| WordPress `--mode=freeze` | Bootstrap / first 200 | 7,989 ms / 13,969 ms | **5,855 ms / 10,738 ms** | **-26.7% / -23.1%** |
| WordPress `--mode=freeze` | 16-VU req/s | 43.49 | 42.28 | **-2.8%** |
| WordPress `--mode=freeze` | Peak cgroup RAM | 993 MiB | **957 MiB** | **-3.6%** |

**Verdict:** Real cold-start (`-19%` to `-27%`) and memory (`-3%`) win, but steady-state throughput drops `3–4%` (less aggressive profile specialization than full C2 warm-up). Keep disabled for peak-throughput configs; useful as an optional deployment flag for short-lived containers.

---

## 5. Original PHP Test Suites Conformance (B1 vs `php-truffle` vs PHP 8.5)

| Suite | PHP 8.5 Oracle | **B1 (`7e6f7f0d`)** | **`php-truffle` (`dd03ab0f`)** | Key Remaining Gaps |
|---|---|---|---|---|
| **Maven JUnit / internal** | — | **684 / 684 PASS** (`php-core` 60/60, `B1Lint` 0) | **309 / 309 PASS** | None |
| **`php-src` `.phpt`** (200 stratified: 40 each `Zend`, `lang`, `json`, `pcre`, `standard`) | 200 / 200 | **175 / 200 (87.5%)** (`17` diff, `8` unsupported, `0` crash) | **179 / 200 (89.5%)** (`15` diff, `4` fatal-mismatch, `2` unsupported/missing, `0` crash) | 5 shared edge-case families (ref/GC/sort/shuffle); B1: `constexpr` object cast, lazy objects |
| **`laravel/framework v13.42` PHPUnit 12.5** (`tests/Support/*`, 50 files, 43 loadable on PHP) | 43 / 43 loadable | **36 / 43 (83.7%) exact 1:1 match** (zero shims; `SupportArrTest` 88/509 & `EventFake` 11/28 100% match) | `Arr` 86/88, `Str` 259/268, `Stringable` 133/140 (shimmed `memory_reset_peak_usage`) | **B1:** `mbstring ISO-8859-1`, `settype()` to `object`, `ReflectionClass::newLazyGhost`. **Truffle:** `iconv_strlen()`, `json_validate()`, `ISO-8859-1` |
| **WordPress Core / WooCommerce PHPUnit** | Blocked in image (`gd`) | — | — | Requires building `tests/wp-phpunit/php.Dockerfile` with `gd` + `woocommerce/woocommerce` repo |

### Correctness & Stability Fixes Landed During This Diagnostic Pass
- **`7fafd23d`:** Pass `$this` silently by value to by-reference parameters (`WC_Data_Store::read(&$data)` in WooCommerce, verified against `php:8.5-cli`).
- **`e44e6dd2`:** Added `localeconv()` C-locale builtin (unblocked WooCommerce `wc_format_decimal` — eliminated 8/10 HTTP 500s).
- **`207a133d`:** Added PHPUnit 12 builtins (`get_declared_classes/interfaces/traits`, `gc_status/enable/disable/mem_caches`, `memory_reset_peak_usage`, `zend.enable_gc`).
- **`77fdee56`:** Multi-pass `collectCycles()` + `destructibles` shutdown loop in `B1RequestContext.endRequest()`, automatic `docroot` cwd in `B1HttpMain.bootstrap()`, and `B1Thrown.getMessage()` / `describeGcRoots()` diagnostics — **eliminated 58 surviving GC roots / 456 worker restarts on WooCommerce and `EventFake` GC root leak in Laravel PHPUnit**.
- **`708061f7`:** Restore scalar constants before `objectPlans.allocate(ctx)` in `B1BootstrapSnapshot` (unblocked WooCommerce `--mode=freeze` `ObjectCache::$default_expiration = HOUR_IN_SECONDS`).
- **`7e6f7f0d`:** Fixed `Serializable::unserialize(string $data)`, added `getmypid()`, string/float `range()`, and `ini_set("precision")` (lifted Laravel `tests/Support` from `27/43 → 36/43`).
- **`297d80e2` (`exp016`, KEEP):** Zero-alloc `PhpNumericString.parse` (`<= 18` digits), zero-`ArrayList` `B1Object.clear`, and in-place `B1Bytes.concat3` (`+2.6%` Laravel `mix3`/`mix2`, `+1.7%` WP `--mode=freeze`, `-3.0%` Young GC).

---

## 6. Design Rules for Next Optimization Waves

Derived directly from the PMU roofline (`Minst/req = 1.55–2.68×`, `Frontend Bound = 37–45%`, `L1i MPKI = 30–38`) and the `exp011–exp017` results:

1. **Every optimization must cut `Minst/req` and/or code footprint (`L1i MPKI`).** Adding new `B1Callable` subclasses, polymorphic fast-path branches, or larger bytecode sequences (`exp011`, `exp013`, `exp017`) hurts L1i/Frontend Bound more than any minor GC saving.
2. **Primary high-leverage targets (affect Laravel, WordPress, and WooCommerce equally):**
   - **Cut refcount instructions (`~11%` leaf CPU):** widen compile-time non-counted / scalar type inference in `B1Analysis` so `B1BytecodeEmit` elides `B1Object.retain` / `B1Frame.releaseOwned` / `unwindOwned` calls completely (cuts BOTH `Minst/req` AND bytecode size / `L1i MPKI`!).
   - **Cut `B1Frame` / `boxLong` / `B1Array` instructions & allocations (`~15–20%` leaf + `32 MB/req` WP):** eliminate redundant boxing on loop indices / array keys and reduce COW/array allocations.
   - **Cut `forwardPackedTarget` / `forwardFixed` overhead (`~10–13%` leaf):** streamline callback dispatch without increasing polymorphism or code size.
   - **Memory footprint (`889–1,206 MiB` vs `65–135 MiB` PHP):** separately track `-Xms` / live heap vs PHP-FPM once instruction count closes the throughput gap.

---

## 7. Follow-Up Protocol v2 Calibration & Hardware Instruction Audit (2026-12-09)

Following an independent two-model methodology audit (Neon XHigh + Claude Fable 5.2), we upgraded the benchmark harness to **Protocol v2** ([experiments/PROTOCOL.md](../experiments/PROTOCOL.md): deterministic fixed-`N` k6 iterations, process-scoped `perf stat -p <java_pid>` with `100%` PMU coverage, `Compiler.queue == 0` steady-state gating, `ABBA + BAAB` 4 launches/arm, and integration-branch banking on `exp/w5-11-bank`) and directly tested several key roofline hypotheses `[M]`:

| Check | Measured Result `[M]` | Architectural Takeaway |
|---|---|---|
| **`A1` A/A Calibration** (`exp016` vs `exp016`, `8/8` valid) | `SE_M = 0.35–0.38%` (`θ_M = 1.06/1.13%`), `mix3 SE_C = 1.21%` (`θ_C = 2.42%`), `mix2 SE_R = 16.3%` | Gate on exact worker `Minst_u/req` (`99.5–99.8%` of user instructions); treat `mix2` `C`/`R` as noise `< 17%`. |
| **`A2` Ground-Truth Anchor** (`exp000` `c112f0a5` → `exp016`) | `Minst_u/req −9.4%` (`mix2`) / `−8.8%` (`mix3`), `mix3 req/s +8.2%` (`451.1 → 488.0`) | Confirms Winner's Curse in earlier single-ABBA compounded claims; all cumulative numbers now come from anchors / Stack Confirmation. |
| **`A5` C2 `PrintInlining` & `-XX:-ClipInlining`** | `Date__isoFormat::run` (`7,423 B`) hits `203/231` `'size > DesiredMethodLimit'` failures; `-XX:-ClipInlining` cuts `Minst −4.0%`, **but `L1i MPKI +11%` & `IPC −4.0%` leave `Mcyc`/`req/s` flat (`0%`)** | Inlining more RC helpers trades instructions for L1i stalls at 0 net gain — calls must be **eliminated**, not duplicated. |
| **`A8` Physical P-cores (`2w` CPUs `0,2`) vs SMT (`4w` `0–3`)** | `2w` reaches **`IPC 2.73` (`mix2`) / `2.40` (`mix3`)**, `4w` SMT adds `+23–26%` total throughput; **`L1i MPKI` (`40 vs 32`) & `FE-bound` (`40–45%`) do NOT drop without SMT** | B1's `32–44` L1i MPKI & `40%+` Frontend Bound are intrinsic to generated code footprint, NOT an SMT artifact. |
| **`A9` WP Heap Sizing** (`-Xmx1g` vs `512m`, `ParallelGC`, `NewRatio=1`) | Young GCs halved (`1,785 → 909`, pauses `5.6 → 3.1 s` = `0.44 ms/req`), `Mcyc −0.5%`, `req/s +0.8%`, `+557 MiB` peak RAM | Heap/GC is NOT the bottleneck (`J28-A` already uses `ParallelGC`, not G1; `512m` remains optimal). |
| **`A7` Hardware Instruction Profile** (`perf record -e instructions:u` + `Compiler.perfmap`, `98.3–98.8%` resolved on `exp019`) | `String.equals`/`HashMap.getNode`/`MethodMap.get` dropped to **`~0%`**; WP `restoreBootstrap` (`0.87%`) + `endRequest` (`0.75%`) = only **`~1.6%`** | Per-request WP freeze restore is NOT a major limiter; remaining top targets are `B1PropSite` (`7.2%` incl WP / `slotOfSlow` `3.14%`), `B1Frame.unwindOwned` (`5.11%` self WP), and `B1Array.*` (`15.3%` incl WP). |
| **Banked Progress (`exp019` + `exp020` on `exp/w5-11-bank`)** | Laravel `mix2` **`105.0 → 98.29 Minst_u/req`** (`< 100M`!), `mix3` **`46.3 → 43.39 Minst_u/req`** (`~−7.2%`), **`mix3 req/s` `510 → 555.0` avg / `562.5` peak** (`93–95%` PHP-FPM `594.5`), `CodeCache` flat (`71.75 MB`), `0/207` diffs, `gcRoots = 0` | Clean instruction removal without code growth converts `1:1` into cycle and throughput gains. |
