# W5-11 Cross-Model Instruction-Reduction Review: B1 vs. `php-truffle` (2026-12-09)

Following the hardware roofline diagnosis ([b1-roofline-diagnosis.md](b1-roofline-diagnosis.md)) — which established that B1 already exceeds PHP-FPM and FrankenPHP on microarchitectural IPC (`1.78` vs `1.29`/`1.43` on Laravel `mix2`, `1.20` vs `0.95` on WordPress `GET /`) while paying **`1.55–2.68×` more retired instructions (`Minst/req`)** and **`2×` higher `L1i MPKI` (`30–38` vs `14–26`, Frontend Bound `37–45%`)** — we commissioned a **2×2 independent read-only architectural review** across both engines:

- **Engine 1 — B1** (`main` @ `4956987b`, post-`exp016`, OpenJDK 28-ea+20):
  - **Neon XHigh** (`minst-b1-neon`)
  - **Fable 5.2 High** (`minst-b1-fable`)
- **Engine 2 — `php-truffle`** (`fix/truffle-named-args` @ `dd03ab0f`, GraalVM JDK 25):
  - **Neon XHigh** (`minst-truffle-neon`)
  - **Fable 5.2 High** (`minst-truffle-fable`)

All four reviewers worked strictly from code, JFR/PMU telemetry, and the `exp001`–`exp017` ABBA history without seeing each other's reports.

---

## 1. B1: Cross-Synthesis (Neon vs. Fable 5.2)

### 1.1 High-Confidence Consensus Levers
Both reviewers independently converged on the exact same structural diagnosis and rules for `exp018+`:

1. **`Minst/req` and `L1i MPKI` are the same problem.** Past regressions (`exp004`, `exp008`, `exp009`, `exp011`, `exp013`) all *added* classes, condy PICs, cache arrays, or `B1Callable` subclasses on top of a `37–45%` frontend-bound footprint. Every winning optimization must **simultaneously delete retired instructions and shrink (or keep neutral) native code size** — with **zero** new `B1Callable` subclasses and **zero** condy PIC classes.
2. **Flat per-context symbol-indexed tables** (exact pattern of `functionSites[]` on `B1RequestContext`) for:
   - global constants (`constantSites[]`, replacing `foldNamespace()` + up to 4 `HashMap.getNode` probes per read),
   - class references (`classSites[]` for `Foo::bar()`, `Foo::BAR`, `Foo::class`, `instanceof`, static properties, and link-time parsed class types),
   - cached frozen `ClassDef.nameBytes` (zero-alloc `self::class` / `static::class` / `get_class()`),
   - compile-time `fixedScope` baked into existing `B1PropSite`/`B1MethodSite` (skipping dynamic `ctx.scope()` on 95%+ of non-closure/non-trait property and method sites).
   - *Directly solves `exp004`'s failure (`-1.4% / -4.9%`, +1,559 LOC condy PIC bloat).*
3. **`Mode.JVM_LOCAL` call-protocol & prolog/epilog diet:**
   - Fold triple presence checks (`bindFastFixed` + `OMITTED` branch + `UNDEF` check) on required positional params; skip `UNDEF` pre-initialization for params `0..required-1`; skip `checkFast` on untyped/`mixed` required params (95% of WordPress).
   - Zero-call fast path for 0-parameter functions (`if (argv != null || a0 != OMITTED) ...`).
   - Single callsite `callee.hasByRef` check for pure arguments instead of `N` per-argument checks.
   - Lazy `m0..m3` trace mirrors and partial `B1Frame.retire()` clearing (`0..passed` instead of 4 unconditional writes + write barriers).

### 1.2 Key Divergences & Calibration

| Dimension | **Neon XHigh** | **Fable 5.2 High** |
|---|---|---|
| **Profiling blind spot** | Grounded in JFR leaf weights + static bytecode audit. | **Caught a major JFR blind spot:** JVM hidden classes are dropped by JFR, so the apparent leaf time of `forwardFixed` (`4.5–6.1%`) and `forwardPackedTarget` (`5.1–7.2%`) is mostly **generated PHP code self-time folded into the nearest visible caller**. Mandates **Step 0: JFR/perf with `-Db1.profileClasses=true`** (`B1Compiler.java:490`) before large refactors. |
| **Borrowed parameters (`borrowSafe`)** | Ranks **#1** (`-10–18%` Minst, `-4–6` L1i MPKI): caller-borrow-by-default for non-boxable CVs + `borrowSafe` callees skipping `retain → move → take → unwindOwned`. | **Skeptical on non-leaf callees:** warns that `global $x; $x = null` or re-entrant callbacks inside a callee can invalidate a borrowed caller CV under `D17` unless proven unreachable/unaliased across all transitive calls. |
| **Hidden-class footprint & L1i** | **Codegen shrink:** drop `LEAF_INLINE_LIMIT = 326` unreachable `nop` padding on loop-free leaves (which currently blocks C2 inlining of tiny getters/predicates!), emit only reachable `invoke0..3` stubs (`-55–65%` stubs), always sink cold/cleanup blocks to method tail (`-6–10` L1i MPKI, `-25–35%` CodeCache). | **Flag + chunking levers:** test `-XX:CompileCommand=dontinline` on medium replicated helpers (`B1Object.retain`, `B1Frame.releaseOwned`, etc.) first as a zero-code L1i probe; keep oversized WordPress functions in `Mode.JVM_LOCAL` via generalized single-entry region outlining instead of falling back to chunked `Mode.FRAME` (`-5–12%` WP est.). |
| **Dynamic callbacks (`WP_Hook`)** | Ranks **#3** (`-10–15%` WP): version-validated `CallbackCache` on request-local `B1Array` (`[$obj,'m']`), precomputed `B1Closure.simpleInvoke`, cached `B1Bytes` syntax bits, and gating `B1Builtin.framed()` on `ctx.hasNamedExtras()`. | Lower priority until `-Db1.profileClasses=true` confirms how much of `forward*` is actual dispatch vs. folded generated PHP code. |
| **Projected Top-7 Ceiling** | **Optimistic:** `-30–38%` Laravel `mix2` (`410–485 req/s`), `-25–33%` `mix3` (`780–900 req/s`), `-42–50%` WP `freeze` (`72–90 req/s`). Notes FrankenPHP `915` on `mix3` also requires lazy/COW `B1BootstrapSnapshot.restore`. | **Conservative:** `-12–22%` Laravel (`mix3` `600–680 req/s` — beats PHP-FPM `627`, not FrankenPHP `915`), `-12–25%` WP (`42–50 req/s`) without an unboxed value model (Valhalla value classes / tagged scalars). |

### 1.3 Verified Bugs Found Directly in B1 Code (Low-Risk Surgical Wins)
Neon identified three concrete, code-verified bugs with zero architectural risk:

1. **`B1Object.drop()` repeated-`dropNonZero` bug (`B1Object.java:1712-1729` vs `B1CycleCollector.java:129-132`):**
   `B1CycleCollector.scalarDropped()` sets `gcState = ++clock` (`> 0`), so `gcState >= 0` stays `true` forever after. Every subsequent non-zero drop of a scalar-only `B1Object` still calls `dropNonZero() → B1WeakClasses.mapKey() → cycles.scalarDropped()` instead of taking the 3-instruction fast path (unlike `B1Array.release()`, which already uses `trackDrop`). Fix: guard on `gcState >= 0 && (hasCounted || gcState <= ctx.cycles.epoch)` and flag WeakMap-keyed objects on insertion.
2. **`B1Array.dimBytes()` completely ignores `ctx.lastArray` (`B1Array.java:458-461` vs `476-515`):**
   `issetBytes()` and `hasBytes()` populate the 4-field `ctx.lastArray / lastKey / lastVersion / lastPos` cache for `if (isset($a['k'])) return $a['k'];`, and `B1Array.dim()` reads it — but `dimBytes()` (emitted for every literal `$a['k']` lookup) never checks `ctx.lastArray`! Additionally, `positionBytesIdent()` re-probes slot `s` instead of `(s + 1) & mask`, and `scanBytes()` on unhashed `size <= 6` arrays falls through to `Arrays.equals` because `B1Bytes.sealed()` leaves `hash == 0`.
3. **Missed scalar inference in `B1Analysis` (`B1Analysis.java:737-743, 785, 1508`):**
   `scalar()` only marks `Convert("float")` as scalar (missing `"int"`, `"string"`, `"bool"`!), `scalarBuiltin()` rejects leading-backslash calls (`\strlen`, `\is_array`, `\sprintf` used heavily in Laravel), and `foreach` key CVs on proven `B1Array` sources are unconditionally stripped from `scalarCvs`.

---

## 2. `php-truffle`: Cross-Synthesis (Neon vs. Fable 5.2)

### 2.1 Unanimous Strategic Verdict
Both reviewers independently reached the **exact same conclusion**:

- **The `41×` Laravel gap (`12.5` vs `518 req/s`) is NOT steady-state engine speed:** B1 runs Laravel in `--mode=worker`, whereas Truffle's `HttpMain` cold-boots a fresh polyglot `Context` on every request; `/up` (`mix1`) hits an HTTP 500 error path (`RouteCacheCommand` missing); and `1–2k` requests finish while Truffle is still warming up on 4 shared CPUs. The clean per-request comparison is `mix2`: `10.7` vs `255` (`~24×`).
- **#1 architectural lever:** `--mode=worker` (Laravel: `4–17×`) + `--mode=freeze` (WP/Woo: `1.5–1.8×`) + COW `Builtins` snapshot + link classes once per `PhpLanguage`/engine + `ValidateTimestamps=false` (kill per-request `stat()`).
- **Shared steady-state levers:** pass `PhpContext` in frame arguments (`ARG_CONTEXT`, replacing ~90 B TLS `PhpContext.get`), `D17` static refcount elision, widen/fix polymorphic `ResolveMethod` (`limit=4`), pure hot builtins without `@TruffleBoundary`, and libgraal tuning (`CompilerThreads=1`, `ParallelGC`, `UNCACHED_THRESHOLD > 0` on GraalVM 25.5).
- **Hard ceiling vs. B1:** Even with all 7 optimizations (~2–3 months of work), `php-truffle` tops out at **`~300–400 req/s` Laravel worker** (below B1 `exp016` `518` and far below post-optimization B1 `650–850+`), while paying `2–3×` higher peak RAM and minutes of JIT warm-up. On WordPress/WooCommerce, steady-state Truffle can reach `exp016` territory (`~40–55 req/s` WP) but cannot beat B1 once B1 cuts `Minst/req`. **B1 is unanimously the primary engine to invest in.**

### 2.2 Unique Smoking-Gun Bugs Found in `php-truffle`
Each reviewer caught a separate severe defect worth fixing if `php-truffle` is maintained alongside B1:

- **Fable — Issue 103 (`exit` invalidating ALL compiled frames) is still open at `dd03ab0f`:** `PhpContext.exit()` throws a non-guest exception, causing `resolveThrowable` to execute `transferToInterpreterAndInvalidate()` on every frame on the stack (`do_action`, `WP_Hook::apply_filters`). After 15 exits, WordPress/WooCommerce hooks are permanently pinned in the interpreter (`-13–18%` steady-state loss).
- **Neon — `strict_types=1` stack-walk bomb (`PropNode.java:524-563, 646-648`, `FunctionRootNode.java:78-86`):** Laravel invalidates `noStrictFiles` on request #1, forcing every typed property write/init and `callable`/`self`/`static` param check across `@TruffleBoundary` into a full Truffle stack walk (`SourceLocation.current()` / `Backtrace.userCaller()`, `-30–45%` Minst steady-state on Laravel). Neon also found `Locals.Writes.writeLong()` boxing old values (`5.3%` allocations), `SlotCacheNode.decideForm()` disabling inline array caches in Bytecode DSL loops of large functions, and uncached `SourceFiles.stream()` re-parsing `laravel-serializable-closure://` every request.

---

## 3. Autoresearch Execution Roadmap (`Step 0 → exp018+`)

Execution follows strict single-hypothesis ABBA discipline on `work-laptop` (Opus 5.5 xhigh implementation + Neon adversarial review + `B1Lint` + unit tests + Laravel `mix3`/`mix2`/`mix1` + WP `freeze` ABBA):

| Stage | Scope | Primary Metric Target |
|---|---|---|
| **Step 0 (Diag)** | `-Db1.profileClasses=true` JFR (Laravel + WP `freeze`), `Mode.FRAME` share on WP, `Compiler.CodeHeap_Analytics`, and Fable L4 `dontinline` flag A/B on `exp016` | Unfold hidden-class hotspots & quantify `Mode.FRAME` + `dontinline` L1i lever |
| **`exp018`** | 3 verified low-risk runtime/analysis fixes: `B1Object.drop()` `gcState <= epoch`, `B1Array.dimBytes()` `lastArray` + pre-hashed `scanBytes`, `B1Analysis.scalar()` (`int`/`string`/`bool` + `\builtin`) | Clean opening `-3–6%` `Minst/req` on Laravel & WP, 0 code bloat |
| **`exp019`** | Per-context flat tables (`constantSites[]`, `classSites[]`, `ClassDef.nameBytes`) + `fixedScope` in `B1PropSite`/`B1MethodSite` | `-4–8%` `Minst/req`, cuts `HashMap.getNode` & `ctx.scope()`, avoids `exp004` condy bloat |
| **`exp020`** | Hidden-class footprint diet (`LEAF_INLINE_LIMIT=326` loop-only, reachable-only `invoke0..3`, cold-tail CFG, slim `Mode.JVM_LOCAL` prolog/bind & `retire()`) | **`-6–10` L1i MPKI**, `-25–35%` CodeCache, `-6–10%` `Minst/req` |
| **`exp021+`** | Data-driven from Step 0: choose order among (a) `WP_Hook` / `call_user_func` callback cache, (b) WP `Mode.FRAME → JVM_LOCAL` region outlining, (c) `D17`-sound `borrowSafe` / leaf caller-borrow, and (d) lazy/COW `B1BootstrapSnapshot.restore` | Push Laravel `mix3` past PHP-FPM (`627`) toward FrankenPHP (`915`) and WP `freeze` toward PHP-FPM (`77.6`) |
| **W7 ([JEP 544](https://openjdk.org/jeps/544))** | B1 AOT PHP precompilation (`b1 precompile → app-compiled.jar` on `AppClassLoader`, hybrid JIT fallback for `eval()`/edits) + JDK 28 Leyden `AOTCache` (`JEP 483 + 515 + 544`) — tracked in [b1-plan.md](b1-plan.md) | Deliver precompiled native C2 code for heavy PHP methods (e.g., `Date::isoFormat`, `WP_Query`) on request #1: `>= 70%` faster time-to-steady-state, `<= 1%` steady-state delta |
