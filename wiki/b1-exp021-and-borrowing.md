# B1: Stan po `exp021`, diagnostyka profilu i analiza pożyczania (*borrowing*)

20 grudnia 2026 · Bazuje na `exp/w5-11-bank` (`exp020` @ `9529f776`) + `exp021` · [LOG](../experiments/LOG.md) · [Preregistracja `exp021`](../bench/b1-instructions/exp1/prereg-exp021-builtin-byval.md) · [Weryfikacja `borrow22`](../target/b1-instructions/reviews/borrow22/README.md)

---

## 1. Stan bieżący względem kamieni milowych

| Cel ([PROTOCOL.md](../experiments/PROTOCOL.md)) | PHP-FPM 8.5 + JIT | B1 obecnie (`balanced`) | Luka | Status |
|---|---|---|---|---|
| **Kamień milowy 1:** Laravel 13 `mix3` (`worker`) | 594,5 req/s | **555,0** śr. / **562,5** szczyt (`exp020`) | ~5–7% | Blisko — wystarczą 2–3 kroki po 3–4% |
| **Kamień milowy 2:** WordPress `GET /` (`freeze`) | 76,4 req/s · 198 Minst | **40,21 req/s** · **470,07 Minst_u** (`exp021`) | 2,37× instrukcji | Wymaga zmian strukturalnych (>10%) |
| **Kamień milowy 3:** FrankenPHP `mix2` / `mix3` | 49,8 / 22,3 Minst | 98,3 / 43,4 Minst | ~2× instrukcji | Wymaga zmian strukturalnych |

- **`exp021` (statyczne `byRef(i)==false` dla globalnych builtinów)** uzyskał niezależnie zweryfikowany przez codex (`t1j7`) werdykt **`BANK`** na `exp/w5-11-bank` jako kandydat integracyjny.
- Zmiana produkcyjna (62+/10- LOC) w [B1Analysis.java](../php-b1/src/main/java/pl/codeloom/php/b1/B1Analysis.java) i [B1BytecodeEmit.java](../php-b1/src/main/java/pl/codeloom/php/b1/B1BytecodeEmit.java) + 6 testów w [Exp021BuiltinByValTest.java](../php-b1/src/test/java/pl/codeloom/php/b1/Exp021BuiltinByValTest.java) (w tym P0-C z wymuszeniem `coldBranch*`).
- Testy Surefire na `exp020+exp021`: `php-core` **60/60 PASS**, `php-b1` **716 PASS / 7 skipped / 0 failures/errors** (`B1LintTest` 16/16, `WeekTwoBenchParityTest` 14/14, plus osobno zweryfikowany `W3LifecycleTest.gate1KernelsGivePhpResults` — PASS).
- Skumulowany efekt całego stosu (`exp019 + exp020 + exp021`) wymaga jeszcze osobnego potwierdzenia *Stack Confirmation* wg [PROTOCOL.md](../experiments/PROTOCOL.md).

---

## 2. Co odkryliśmy w Eksperymencie 1 (diagnostyka profilu i C2)

1. **Pełne rozbicie worka `other` (`46,3%` WP / `63,0%` Laravel)** — skrypt [profile_breakdown.py](../bench/b1-instructions/exp1/profile_breakdown.py) (klasyfikacja wyłącznie po klasie właściciela, zgodna z `summary.json`):
   - `[M]` **#1 pojedynczy symbol w `other` w obu aplikacjach:** `B1Builtin.framed` (**1,62%** WP, **2,53%** Laravel).
   - `[M]` **Nieinlinowany `B1Frame` + ownership:** **13,92%** WP (`ownership_4` 7,30% + `frame_other` 5,38% + `frame_lifecycle` 1,24%) i **9,54%** Laravel (`6,07% + 2,45% + 1,02%`). Realny koszt ownershipu jest wyższy, bo część wyinlinowana siedzi w `generated_php` (`22,88%` WP / `20,26%` Laravel).
   - `[M]` **Pozostałe główne bloki:** `B1Array*` + `dim*` = **17,62%** WP / **6,71%** Laravel; `objects_props` = **7,90%** / **9,03%** (`7,49%` bez `B1InternalObject`); `req_ctx_other` = **6,85%** / **14,00%**; `strings_regex` = **5,89%** / **9,22%**.
2. **Korekta założenia o `Mode.FRAME`:**
   - `[M]` Na aktualnym `HEAD` chunkowane `fragmentBlock*` to zaledwie **0,55%** instrukcji WP (**0,00%** Laravel), `coldBranch*` **0,68%**, a `B1Frame.read(int)` (`readFrame`) **0,13%** WP i **0,005%** Laravela. W telemetrii `Dim` 91,9% wykonań WP działa w `JVM_LOCAL`/`LEAF`.
3. **Dlaczego Laravel miał `0` w `builtinAll`:**
   - `[M]` Kod Laravela działa w przestrzeniach nazw (`Illuminate\...`), więc niekwalifikowane wywołania builtinów trafiają do `B1RequestContext.namespacedFunction` (np. `isEnumCastable`: 4× `namespacedFunction`, 6× `hasByRef`) i nie łapią się na warunek `!name.contains("\\")`.
4. **Dlaczego `WP_Hook::apply_filters` odrzuca inlining w C2:**
   - `[M]` W metodzie `run` (`1 868 B`, `127` wywołań) aż **63/127 wywołań (49,6%)** to lifecycle ownership/`kept` (`releaseOwned=19`, `drainKept=13`, `retain=9`, `unwindKept=9`, `keptMark=7`, `unwindOwned=6`; z czego `15/63` to `unwind*`).
   - `[M]` Po weryfikacji aktywnych nmethodów C2 w `compilation.xml` (level 4, stan 0, bez OSR) główną blokadą w `WP_Hook::apply_filters` na `exp020`/`exp021` jest **`NodeCountInliningCutoff`**, a nie `DesiredMethodLimit`.

---

## 3. Wyniki `exp021` i poprawki metodologii pomiaru

### 3.1 Wpływ statyczny (`wp-includes`, 1 179 plików / 10 256 funkcji)
Zmierzone przez [FullBuiltinProbe.java](../bench/b1-instructions/exp1/FullBuiltinProbe.java) i [Exp021DeltaProbe.java](../bench/b1-instructions/exp1/Exp021DeltaProbe.java):
- `[M]` `13 134 / 48 348` (**27,2%**) nie-intrinsykowych argumentów `bindVariable` w `2 937` funkcjach WP to jednoznaczne globalne builtiny z `byRef(i)==false`.
- `[M]` Łączny rozmiar bajtkodu `wp-includes`: `20 058 571 → 19 304 864 B` (**−753,7 KB / −3,76%**), `hasByRef` **−25,8%** (`−11 451`), `B1Frame.read/quiet` **−16,0%** (`−11 622`), `B1Frame.store` **−21,6%**, `boxable` **−17,7%**, `scalarCvs` **+18,5%**, `arrayCvs` **+48,3%**, `longCvs` **+9,1%**.
- `[M]` `WP_Hook::apply_filters`: `1 903 → 1 794 B`, `read 6 → 0`, `hasByRef 1 → 0`, `store/drop 1 → 0`. `utf8_uri_encode`: `3 159 → 2 580 B` (−18,3%), `unwindOwned 14 → 4` (−71%), `releaseOwned 12 → 7`.

### 3.2 Pomiar PMU (`exp020` @ `9529f776` vs `exp020+exp021` [`8d72df40`])
- `[M]` **WordPress `GET /` (`freeze`, harness `v3` H2+H3+H6, 8 slotów `R1/R2 + L3..L8`, 4/4 pary zgodne, `home-w2`):**
  - `M_w` (H2, 4 wątki `b1-http`): `484,18 → 470,07 Minst_u/req` (**−2,914%**, `−14,11 M/req`, 95% CI *t* `[−4,24%; −1,58%]`).
  - `C` (`Mcyc/req`): `403,36 → 389,06 M` (**−3,547%**, 95% CI `[−5,86%; −1,17%]`).
  - `R` (`req/s`): `38,75 → 40,21 req/s` (**+3,757%**, 95% CI `[+0,46%; +7,15%]`).
  - `VmHWM` (`peak_mib`): **+2,94%** vs sparowany `R1-B` (`1 034,7 → 1 065,1 MiB`, poniżej `+10%`); `CodeCache`: `119,0 → 117,25 MB`.
  - Kalibracja A/A WP `v3` (3 ważne `home-w2`): `SE_M = 0,08%` (`0,27%` z `L1`), `θ_M <= 0,82%`, `θ_C = 1,70%`.
- `[M]` **Kontrola Laravel (`E21`, orientacyjna, `207/207` URL 0 diff, `gcRoots=0`):** płasko (`mix2` `M +0,48%`, `mix3` `M +0,46%`).
- `[M]` **`LogCompilation` (aktywne C2 `Compiled*.run`, level 4, stan 0, bez OSR: `668` vs `660`):** wzrost inliningu `releaseOwned` (`60,49% → 62,02%`), `retain` (`63,84% → 65,85%`), `unwindOwned` (`0% → 21,38%`); oceny `read` `3 225 → 2 525`. `[H]` Dokładny udział odblokowania inliningu w zysku `−14,11 M` wymagałby osobnego rozbicia „emit-only vs pełne 021”.

### 3.3 Odkrycia metodologiczne w harnessie WP (`lib-v2-wp3.sh` + `calc-v3.py`)
- `[M]` Stary `lib-v2-wp2.sh` robił `wpfetch warm` **po** `GATE_OK`, co dokładało kompilacje w trakcie okna pomiarowego (`d_compiles` 12–33), a `calc-v2.py` przepuszczał do `300`. Nowy `v3` robi `warm oracle` **przed** końcową bramką `home`, dodaje 1 niepunktowane okno `home-pre`, wymusza H2 (`perf stat --per-thread`), ścisłe H3 (`d_compiles <= 10`, `jit <= 2%`) i zapisuje pełny `codelist`.
- `[M]` Spadki `d_php_nmethods` rzędu `−1 021` w `codelist` to sprzątanie metod już w stanie `1` (`non-entrant` C1/tiered), a nie aktywne deoptymalizacje.
- `[M]` Różnice w `cat1.body` między uruchomieniami wynikają z niedeterministycznej kolejności postów o identycznym `post_date` (`2026-11-24T20:26:57+00:00`) w MariaDB (`ORDER BY` + `LIMIT`), a `p1.body` różni się od starego wzorca wyłącznie względną datą (`2 weeks ago` vs `4 weeks ago`).

---

## 4. Analiza *Borrowing* (Poziom 1) — werdykt `NO-GO` dla wersji ogólnej

Przebadaliśmy projekt „all-or-nothing” pożyczania argumentów globalnych builtinów (`Read(id)` nie-`boxable` bez późniejszej mutacji → pominięcie `retain`, `moveArguments`/`B1Builtin.framed`, `releaseOwned`, `unwindOwned`). Sonda statyczna na `wp-includes` wykazała `3 147` kandydatów (`1 523` non-frameless, `3 590` argumentów).

**Adwersarialna weryfikacja wykonawcza (codex `t1j7`, 12 prób na `b1-exp021e20-mr.jar`, [borrow22/README.md](../target/b1-instructions/reviews/borrow22/README.md)) ujawniła 3 niezależne błędy P0 i wydała werdykt `NO-GO` dla wersji ogólnej:**

1. **P0 — Zależność runtime od `.unique()` (`replace.php`):** `array_replace_recursive($a, $b)` dla tablic z referencjami polega na `first.unique() == false` (tj. `refcount >= 2`, gdy zmienna żyje u wywołującego). Brak `retain` powoduje `Unsupported` w `B1ArrayExtraBuiltins:391` (podobne `.unique()` w `B1CoreHost:499`, `B1DateState:613`).
2. **P0 — Reużycie slotu `SEND` bez punktu stałego `needsRc` (`reuse.php`):** w funkcjach `>= 48` instrukcji (`LARGE_BODY_STATEMENTS`) `PhpIrLowerer.slot` reużywa sloty `SEND`. Gdy jeden argument odzyskuje `rcTemp=true`, fallback `moveArguments` oddaje całe wywołanie do `B1Builtin.framed`, który zwalnia niezaretainowane pozostałe argumenty → **`negative PHP refcount`**.
3. **P0 — Podwójne zwalnianie w `Mode.FRAME` (`frame.php`, `later.php`, `inside.php`, `callback.php`):** `Frame.storeTemp` zapisuje wartość w `frame.temps[]`, a przy `!rcTemp` `Frame.release`/`forgetTemp` jej nie czyszczą; następnie `B1Frame.leave` (L2038–2044) skanuje wszystkie niepuste tempy i zwalnia każde `B1Counted` po raz drugi → **`negative PHP refcount`**.

**Wniosek dla *borrowing*:** samo utrzymanie obiektu przez CV nie chroni przed zmianą `.unique()`, błędnym przekazaniem własności ani sprzątaniem `Mode.FRAME`. Ewentualny powrót do *borrowing* ma sens dopiero po pełnej diagnostyce dynamicznej i wyłącznie dla wąskiej *allowlisty* zweryfikowanych builtinów bez `.unique()`, z punktem stałym `needsRc` i osobnym planem RC dla `Mode.FRAME`.

---

## 5. Kolejne kroki (wybór przed kodowaniem `exp022`)

Profil WP jest płaski — kroki po ~3% wystarczą, by pobić PHP-FPM na **Laravelu** (brakuje ~5–7%), ale do zbicia **WordPressa (`470 → 198 M`)** potrzebne są zmiany strukturalne. Trzy kolejne kroki diagnostyczne (bez zmian produkcyjnych przed G2/G5):

1. **Profil dynamiczny `B1Builtin.framed` + RC** na bazie `exp020+exp021` (WP i Laravel): podział po triggerach (`owns`, `outer`, `anyObject`, `named`), arności i typach argumentów.
2. **Rozbicie WP `470 Minst/req` na `restoreBootstrap + endRequest` vs wykonanie PHP** (ocena sufitu dla `lazy freeze`).
3. **Statyczny i dynamiczny zasięg `namespacedFunction` builtinów w Laravelu** (potencjał przeniesienia zysku w stylu `exp021` na Laravela).
