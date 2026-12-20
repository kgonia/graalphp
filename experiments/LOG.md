# W5-11 Autoresearch Log (Append-Only)

---

## exp000 — Baseline (`c112f0a5`)
- **Data:** 2026-12-08
- **Status:** `keep` (punkt odniesienia)
- **Konfiguracja:** `b1-w510f2-mr.jar` @ `c112f0a5`, JDK 28 `J28-A`, 4w / 16 VU, interleaved B1/B2.
- **Wyniki:** `mix3 = 492.0 req/s` (`B1 = 486.7`, `B2 = 497.2`), `mix2 = 238.8 req/s`, `mix1 = 1572.0 req/s`, `/chirps` 1-VU p50 = `10.12 ms`, `Young GC = 447` (`529 ms`), `Full GC = 2`, `peak = 837.5 MiB`, `diffs = 0/207`, `Truffle = 0`, `errors = 0`.
- **Autopsja JFR (`w5-11-jfr-profile-report.md`) + Neon review:**
  - PDO (`0.2%` CPU), HTTP (`0.6%` CPU), GC pauses (`0.48%` wall), locks (`0`) **nie są** wąskimi gardłami.
  - Główne wąskie gardła: (1) `Mode.FRAME` cliff na `Carbon::isoFormat`/`Carbon::get` (~24% CPU), (2) `B1Frame`/calls/RC (~33% CPU + 8.5% RC), (3) `B1MagicCall` (21% incl.) + brak `B1StaticSite`/`B1ConstSite`, (4) alokacje stringów (67% bajtów, ~1.3 GB/s).

---

## exp001 — Bundled String & Allocation Diet (`029136a0`)
- **Data:** 2026-12-08
- **Hipoteza:** Wycięcie pośrednich alokacji stringów (`echo2..4`, `concat3..5`, próg `Tail` 32→16, zero-alloc `PhpNumericString`, `magicNameBytes` cache, zero-alloc `B1Object.clear`) zmniejszy presję na Young Gen (67% bajtów w JFR) i podniesie `mix3` o `+3–6%`. Falsyfikacja: brak poprawy `mix3` lub regresja.
- **Wyniki (vs `exp000`):**
  - `mix3 = 425.2 req/s` (**−13.6%**, `A1 = 416.3` vs `B1 = 486.7`, `A2 = 434.1` vs `B2 = 497.2`)
  - `mix2 = 207.4 req/s` (**−13.2%**), `mix1 = 1495.6 req/s` (**−4.9%**)
  - `/chirps` 1-VU p50 = `10.15 ms` (+0.2%, płasko)
  - `Young GC = 387` (**−13.4%**, `486 ms` vs `529 ms`), `peak = 832.5 MiB`, `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 029136a0`).
- **Wnioski:**
  1. Złamano zasadę „1 hipoteza = 1 eksperyment” (5 zmian naraz).
  2. Mniej Young GC (`−13.4%`) nie przełożyło się na throughput 16-VU — wręcz przeciwnie, 1-VU było płaskie (`10.15 ms`), a 16-VU spadło o `−13.6%` (prawdopodobnie `Tail` 32→16 zwiększył cache-line footprint stringów 16–31 B pod 4 wątkami oraz `concat4/5` przysłoniło `concatBytesLongBytes` i powiększyło metody w C2).
  3. Kolejny krok (`exp002`): **jedna** izolowana zmiana o najwyższym ROI — **M1a: odblokowanie `Facts` + `RUN3` dla metod `Mode.FRAME`** (uderza w klif `Carbon::isoFormat` / `Carbon::get`).

---

## exp002 — M1a: `Mode.FRAME` Facts + `RUN3` (`68a09efa`)
- **Data:** 2026-12-08
- **Hipoteza:** Włączenie `B1Analysis.Facts` (scalar/uncounted temp RC elision, `defined` reads, `scalarMethods`, inline simple parameter/return checks) oraz `RUN3` (`fixedArgs=3`, `invoke3`) dla nie-generatorowych metod `Mode.FRAME` (w tym chunkowanych `fragmentBlock*` jak `Carbon::isoFormat` i `Carbon::get`) podniesie `mix3` o ≥ +5% przy 0/207 diffów. Falsyfikacja: < +1.5% lub złamany guardrail.
- **Wyniki (interleaved B1/A1/B2/A2 vs `c112f0a5`, JDK 28 `J28-A`, 4w / 16 VU):**
  - Runda 1: `mix3 = 500.0` vs `476.7` (**`+4.9%`**!), `mix2 = 240.0` vs `232.1` (`+3.4%`), `mix1 = 1631.1` vs `1609.2` (`+1.4%`), `/chirps` `10.15` vs `10.50 ms` (`−3.3%`), `/chirps_p2` `9.98` vs `10.61 ms` (`−5.9%`).
  - Runda 2 (thermal throttling na obu): `mix3 = 435.6` vs `415.5` (**`+4.8%`**!), `mix2 = 205.2` vs `197.3` (`+4.0%`), `mix1 = 1460.9` vs `1475.1` (`−1.0%`), `/chirps` `10.28` vs `10.34 ms`.
  - Średnia: **`mix3 = 467.8` vs `446.1` (`+4.86%`)**, `mix2 = 222.6` vs `214.7` (`+3.7%`), `peak = 828 vs 816 MiB (+1.4%)`, `GC = 447 vs 447`, `diffs = 0/207`, `Truffle = 0`, `errors = 0`.
- **Decyzja:** **`keep`** (`68a09efa` staje się nowym baseline; **500.0 req/s = 80.6% PHP-FPM** na zimnym przebiegu!).
- **Wnioski:**
  1. Klif `Mode.FRAME` jest w 100% realny — sama część M1a (`Facts` + `RUN3` bez wychodzenia z `Mode.FRAME`) dała czyste, powtarzalne **`+4.9%` / `+4.8%`** w obu rundach!
  2. Kolejny krok (**`exp003` — M1b**): uogólnienie `B1Analysis.coldBranches` outlining (usunięcie bramki `hasPassedArgs`-only w `B1Analysis.java:2270`), żeby `Carbon::isoFormat` i `Carbon::get` mogły wyjść z chunkowania `Mode.FRAME` do `Mode.JVM_LOCAL` (z unboxed `long`/`double` i lokalnymi rejestrami JVM).

---

## exp003 — M1b: Generalized Budget-Triggered `coldBranches` Outlining (`0885f9e1`)
- **Data:** 2026-12-08
- **Hipoteza:** Uogólnienie `B1Analysis.coldBranches` outlining (usunięcie bramki `hasPassedArgs`-only) przeniesie duże metody z `switch`/`if` (8/10 Carbon, 17/22 Laravel, 280/407 WP) z chunkowanego `Mode.FRAME` do `Mode.JVM_LOCAL` i podniesie `mix3` o `+5–15%` względem `exp002`. Falsyfikacja: `< +1.5%` na `mix3` lub złamany guardrail.
- **Wyniki (3 rundy interleaved B1/A1, B2/A2, B3/A3 vs `68a09efa`, `performance` + 45 s cool-down):**
  - R1: `mix3 = 512.1` vs `468.6` (`+9.3%`), `mix2 = 259.7` vs `230.2` (`+12.8%`), `/chirps = 9.39` vs `10.54 ms`
  - R2: `mix3 = 423.5` vs `473.0` (`−10.5%`), `mix2 = 234.9` vs `225.2` (`+4.3%`), `/chirps = 10.08` vs `10.50 ms`
  - R3 (tie-breaker): `mix3 = 441.2` vs `445.9` (`−1.1%`), B wygrało `mix1`/`mix2`/`mix3`.
  - **3-rundowa średnia:** **`mix3 = 458.9` vs `462.5` (`−0.8%`)**, `mix2 +3.0%`, `mix1 −0.3%`, `/chirps` 1-VU `9.82` vs `10.42 ms` (`−5.8%`), `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 0885f9e1`).
- **Wnioski:**
  1. Protokół z parą rozstrzygającą B3/A3 uratował nas przed wciągnięciem +1 479 linii złożonego kodu na podstawie jednego szczytowego przebiegu R1 (`512.1`).
  2. Na 1 VU outlining przyspieszył `/chirps` o `−5.8%`, ale na 4 wątkach (16 VU) dodatkowy kod/helpery i wyższe alokacje Young GC (`+6.7%`) skasowały zysk.
  3. Kolejny krok (**`exp004` — M3a**): zamiast powiększać generowany bajtkod, uderzamy w **małe, chirurgiczne zero-alloc hot-pathy w runtime** wskazane jednocześnie przez JFR i Neona — najpierw **M3a: zero-alloc `B1DateClasses$Held` (`820 MB/min` w JFR) + `B1MagicCall` bez `new B1Array`? Nie — 1 hipoteza = 1 eksperyment!** Najpierw samo **`B1DateClasses` (`Held` elimination)**, albo **`M4` (Unified `CountedValue` single-`instanceof` RC — celuje w `8.5%` CPU w JFR w 150 LOC!)**.

---

## exp004 — M2: `B1StaticSite` + `B1ConstSite` (`ConstantDynamic` PICs) (`512038e7`)
- **Data:** 2026-12-08
- **Hipoteza:** Dodanie 4-slot + 64-overflow write-once `ConstantDynamic` PIC-ów `B1StaticSite` i `B1ConstSite` + cache `ClassDef.nameBytes` + reużywany `B1MagicCall` dla `__callStatic` obniży koszt static dispatch/Facade i podniesie `mix3` o `+4–8%`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (6 rund vs `68a09efa`, w tym odwrócona para `A3 → B3` na `balanced`):**
  - R1 (`B1→A1`): `mix3 = 490.6` vs `474.9` (`+3.3%`)
  - R2 (`B2→A2`): `mix3 = 428.4` vs `485.8` (`−11.8%`)
  - R3 (`A3→B3`, odwrócona kolejność): `mix3 = 426.2` vs `455.1` (**`−6.4%`** — A przegrało nawet na 1. slocie!)
  - ABBA avg (`B1,A1 + A3,B3`): `458.4` vs `465.0` (`−1.4%`); 6-run avg: **`−4.9%`**, `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 512038e7`).
- **Wnioski:**
  1. Wbrew intuicji, `B1StaticSite`/`B1ConstSite` (+1 559 LOC) nie przyspieszyło `mix3` — wręcz przeciwnie, 4-slot + 64-overflow site na wywołaniach statycznych/stałych był wolniejszy w C2 niż dotychczasowa ścieżka.
  2. **Kluczowa obserwacja z `exp001`–`exp004`:** jedynym czystym `keep` (`exp002`, `+4.9%`) była zmiana, która **usuwała** pracę/kod z gorącej ścieżki (zero nowych dużych struktur w bajtkodzie).
  3. Kolejne kroki: (a) szybki re-test gotowego `b1-exp003-mr.jar` na czystym `balanced` + symetrycznym ABBA (`B1→A1→A2→B2`), (b) **`exp005` (M4 — Unified `CountedValue` single-`instanceof` RC, ~150 LOC!)** celujące prosto w `8.5%` CPU na RC w JFR.

---

## exp003b — M1b Re-test on `balanced` + Symmetric ABBA (`ee8ebaf5`)
- **Data:** 2026-12-08
- **Hipoteza:** Poprzedni `discard` `exp003` był artefaktem throttlingu `performance` w niesymetrycznej kolejności `BABA`. Pod płaskim `powerprofilesctl=balanced` i symetrycznym ABBA (`B1 → A1 → A2 → B2`) `exp003` wygra czysto z `exp002`.
- **Wyniki (`b1-exp003-mr.jar` vs `b1-exp002-mr.jar`, `balanced` start+end, ABBA):**
  - `mix3`: `B1 = 456.6`, **`A1 = 482.5` (`+5.7%`)**, **`A2 = 497.0` (`+2.4%`)**, `B2 = 485.4` → **avg `489.8` vs `471.0` (`+4.0%`, 2/2 win!)**
  - `mix2`: **`245.1` vs `229.8` (`+6.7%`)**, `mix1`: **`1618.1` vs `1585.4` (`+2.1%`)**, `/chirps` 1-VU: **`10.31` vs `10.66 ms` (`−3.3%`)**, `diffs = 0/207`.
- **Decyzja:** **`keep`** (przywrócono `exp003` jako `ee8ebaf5` — nowy baseline to **`exp002 + exp003`**, łącznie **~+9.1%** nad `exp000`!).
- **Kolejny krok (`exp005` — M4):** Unified `CountedValue` (depth-1 primary-super `instanceof` RC, `retainB=14`, `releaseB=13`, `arrayReleaseB=35`).

---

## exp005 — M4: Unified `CountedValue` Single-`instanceof` RC (`fd5e2e28`)
- **Data:** 2026-12-08
- **Hipoteza:** Zastąpienie podwójnego sprawdzenia `B1Counted || PhpResource` pojedynczym depth-1 primary-super `instanceof CountedValue` (`retain=14 B`, `release=13 B`, `B1Array.release=35 B`) obniży narzut RC (`8.5%` CPU w JFR) i podniesie `mix3` o `+3–6%`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (balanced ABBA vs `b1-exp003-mr.jar`, `t18z`):**
  - `mix3`: `B1 = 467.6`, `A1 = 473.9`, `A2 = 469.0`, `B2 = 499.0` → **avg `471.5` vs `483.3` (`−2.5%`)**
  - `mix2`: `234.4` vs `241.2` (`−2.8%`), `mix1`: `1622.2` vs `1620.7` (`+0.1%`), `/chirps` p50: `10.63` vs `10.36 ms` (`+2.6%`), `youngGC`: `484.5` vs `486.5`, `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert fd5e2e28`).
- **Wnioski:**
  1. W HotSpot C2 obecny rozdział `B1Counted` (szybka, monomorficzna/wąska ścieżka) + `PhpResource` (zimna ścieżka w `retainOther`/`releaseOther`) był szybszy niż ogólna nadklasa `CountedValue` wymagająca dodatkowego downcastu na gorącej ścieżce.
  2. Kolejny krok (**`exp006` — M3a**): eliminacja alokacji `new Held(a, b, c, d)` w `B1DateClasses.dispatch` (`820 MB/min` w JFR na gorącej ścieżce Carbona!).

---

## ref_fpm — Native PHP-FPM 8.5.13 + OPcache + Tracing JIT (`balanced`)
- **Data:** 2026-12-08
- **Konfiguracja:** `w5-4-php-fpm:8.5.13` (`opcache.enable=On`, `opcache.jit=tracing`, `opcache.jit_buffer_size=64M`, `pm=static`, `pm.max_children=4`) + `nginx:alpine`, `balanced` start+end.
- **Wyniki:** **`mix3 = 594.5 req/s`**, `mix2 = 360.3 req/s`, `mix1 = 886.5 req/s`, `/chirps` 1-VU p50 = `7.07 ms`, `/chirp_1` = `3.16 ms`, `/up` = `1.34 ms`, `diffs = 0/207`.
- **Porównanie z B1 (`exp002+exp003` na `balanced`):** B1 jest już **1.83× szybsze na `mix1`** (`1 618` vs `887`) i **1.47× szybsze na `/up` i `/chirp_1`**, a cała luka do pobicia PHP-FPM (`594.5`) siedzi w pętli per-rekord `/api/v1/chirps` (`10.31` vs `7.07 ms` — wystarczy zejść do `~8.0 ms`).

---

## exp006 — M3a: Zero-Alloc `B1DateClasses$Held` (`3a098c0e`)
- **Data:** 2026-12-08
- **Hipoteza:** Całkowita eliminacja `new Held(a, b, c, d)` w `B1DateClasses.dispatch` (`820 MB/min` w JFR) + `formatBytes` podniesie `mix3` o `+2–5%`. Falsyfikacja: `< +1.5%` lub brak powtarzalności.
- **Wyniki (3 pary balanced vs `b1-exp003-mr.jar`, `t18z`):**
  - R1 (`B1→A1`): `515.3` vs `478.0` (`+7.8%`)
  - R2 (`A2→B2`): `475.8` vs `490.0` (`−2.9%`)
  - R3 (`A3→B3`, tie-breaker): `474.9` vs `493.4` (`−3.7%`)
  - **3-parowa średnia:** `mix3 = 488.7` vs `487.1` (**`+0.3%`** — szum, wygrana tylko 1/3 par), `mix2 +0.4%`, `mix1 +0.6%`, `/chirps` `10.32` vs `10.41 ms`, `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 3a098c0e` → `7007a8ae`).
- **Kolejny krok (`exp007` — M3b):** Zero-alloc `B1MagicCall` (`EMPTY_FROZEN` 0-arg, pooled 1–4 arg arrays, per-`ClassDef` `MagicCallTable` cache) + `B1Object.callMagic` bounded sealed `B1Bytes` name cache + inline 1-slot guard.

---

## exp007 — M3b: Zero-Alloc `B1MagicCall` + `B1Object.callMagic` Name Cache (`d2d34f41`)
- **Data:** 2026-12-08
- **Hipoteza:** Usunięcie alokacji w `B1MagicCall` (`EMPTY_FROZEN` dla 0-arg, pulowane 1–4 arg tablice, per-`ClassDef` `MagicCallTable` cache) + cache nazw `B1Bytes` i inline 1-slot guard w `B1Object.callMagic` obniży koszt `__call`/`__get` w pętli Eloquenta (`21%` incl. CPU w JFR) i podniesie `mix3` o `+3–6%`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (balanced ABBA vs `b1-exp003-mr.jar`, `t18z`):**
  - `mix3`: `B1 = 509.7`, **`A1 = 515.0`**, **`A2 = 517.7`**, `B2 = 488.0` → **avg `516.4` vs `498.9` (`+3.5%`, obie A > obie B!)**
  - `mix2`: **`260.1` vs `243.8` (`+6.7%`)**, `mix1`: **`1 653.1` vs `1 608.9` (`+2.8%`, 1.86× PHP-FPM!)**, `/chirps` 1-VU p50: **`9.87` vs `10.34 ms` (`−4.5%`)**, `youngGC`: **`476` vs `487` (`−2.3%`)**, `diffs = 0/207`.
- **Decyzja:** **`keep`** (`d2d34f41` staje się nowym baseline = **`516.4 req/s` `balanced` = `86.9%` PHP-FPM `594.5`!**).
- **Kolejny krok (`exp008` — M3c):** Bezpośrednia ścieżka callbacków w `array_map` / `array_filter` (`invoke1`/`invoke2` bez `Object[]`/`B1ArgCollector`/7-ramkowego `callSlice`) + redukcja zbędnych `B1ArgFrame` w `B1Builtin` (celuje w `array_map` `65%` incl. CPU i `Object[]` `10.5%` alokacji w JFR).

---

## exp008 — M3c: Direct Callback Fast Paths in `B1ArrayBuiltins` + `B1Builtin` `B1ArgFrame` Trim (`4c317f4f`)
- **Data:** 2026-12-08
- **Hipoteza:** Bezpośrednie wywołania `invoke1`/`invoke2` dla callbacków w `B1ArrayBuiltins` (`map`/`filter`/`reduce`/`walk`) bez `Object[]`/`B1ArgCollector` + przycięcie zbędnych `B1ArgFrame` w `B1Builtin` podniesie `mix3` o `+3–6%` względem `exp007`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (balanced ABBA vs `b1-exp007-mr.jar`, `t18z`):**
  - `mix3`: `B1 = 519.5`, `A1 = 508.6`, `A2 = 488.9`, `B2 = 491.8` → **avg `498.8` vs `505.7` (`−1.4%`, przegrana w 2/2 par!)**
  - `mix2`: `255.0` vs `255.4` (`−0.2%`), `mix1`: `1 639.3` vs `1 664.8` (`−1.5%`), `/chirps` p50: `10.07` vs `9.64 ms` (`+4.5%`), `youngGC`: `466` vs `464`, `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 4c317f4f`).
- **Wnioski:**
  1. `exp007` (`d2d34f41`, szczyt `519.5 req/s` na `balanced`, `/chirps = 9.64–9.87 ms` = **87% PHP-FPM**) pozostaje naszym najlepszym baseline.
  2. Czas na **nowy 60-sekundowy profil JFR na `b1-exp007-mr.jar`** (po skumulowanych `exp002 + exp003 + exp007`), żeby z chirurgiczną precyzją zobaczyć nowe Top-5 wąskich gardeł pod ostatnie `+15%` do pobicia PHP-FPM (`594.5 req/s`).

---

## exp009 — PIC: Canonical `ClassDef`s + Remove Cross-Worker `e0` Thrashing (`144c4ea3`)
- **Data:** 2026-12-08
- **Hipoteza:** Kanoniczne `ClassDef`y w `B1ClassDecl` + usunięcie nadpisywania `e0` między 4 workerami w `B1MethodSite` (`26 B`) i `B1PropSite` (`28 B`) wyeliminuje `973 MB/min` `B1MethodSite$Entry` i podniesie `mix3` o `+4–10%`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (balanced ABBA vs `b1-exp007-mr.jar`, `t18z`):**
  - `mix3`: `B1 = 513.9`, `A1 = 499.8`, `A2 = 506.4`, `B2 = 488.9` → **avg `503.1` vs `501.4` (`+0.3%` — szum)**
  - `mix2`: `249.4` vs `247.1` (`+0.9%`), `mix1`: `1 655.2` vs `1 625.5` (`+1.8%`), `/chirps` p50: `10.35` vs `10.19 ms`, `youngGC`: `457` vs `462.5` (`−1.2%`), `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 144c4ea3`).
- **Wnioski:**
  1. Mimo wyeliminowania `e0` overwrite, realny wpływ na `mix3` to tylko `+0.3%` (za mało dla +1 267 LOC).
  2. Nowy cel (**`exp010`**) prosto z #1 w JFR po `exp007`: **`B1Callable.callSlice` (`5.98%` leaf, `57.2%` incl.) + `B1CoreBuiltins.callUserFunc` (`45.0%` incl.) + `B1ArgCollector` (`2.36%` leaf, `950 MB/min` + `8.05 GB/min` `Object[]`)** — bezpośrednia ścieżka `call_user_func` / `call_user_func_array` / `forward` dla 0–3 argumentów bez alokacji `B1ArgCollector` i `Object[]`!

---

## exp010 — Zero-Alloc `call_user_func` / `forward` / `B1ArgCollector` (`0557d234`)
- **Data:** 2026-12-08
- **Hipoteza:** Bezpośrednie zero-alloc ścieżki 0–3 arg w `B1CoreBuiltins.callUserFunc` / `B1RequestContext.forward` / `forwardOwned` / `callableResult` + pulowany inline-slot `B1ArgCollector` wyeliminują #1 hotspot z JFR (`B1Callable.callSlice` `5.98%` leaf / `57.2%` incl., `B1ArgCollector` `950 MB/min`, `Object[]` `8.05 GB/min`) i podniosą `mix3` o `+4–8%`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (balanced ABBA vs `b1-exp007-mr.jar`, `t18z`):**
  - `mix3`: `B1 = 493.1`, **`A1 = 532.5`**, **`A2 = 506.1`**, `B2 = 487.6` (B płaskie w 1.1%!) → **avg `519.3` vs `490.4` (`+5.9%`, obie A > obie B!)**
  - `mix2`: **`260.6` vs `241.1` (`+8.1%`!)**, `mix1`: **`1 684.0` vs `1 640.0` (`+2.7%`, `1.90×` PHP-FPM!)**, `/chirps` 1-VU p50: **`10.04` vs `10.29 ms` (`−2.4%`)**, `youngGC`: `453.5` vs `455.5`, `diffs = 0/207`.
- **Decyzja:** **`keep`** (`0557d234` staje się nowym baseline — **`+19.6%` kumulatywnie** nad `exp000`, szczyt **`532.5 req/s` `balanced` = `89.6%` PHP-FPM `594.5`!**).
- **Kolejny krok (`exp011`):** Lean `B1Frame` (`releaseOwned` `2.76%` + `boxLong` `2.08%` + `bindFastFixed` `1.49%` + `unwindOwned` `1.33%` + `enterFast` `0.93%` = `~9%` leaf CPU w JFR!).

---

## exp011 — Lean `B1Frame` Hot-Path (`8d6bc7d2`)
- **Data:** 2026-12-08
- **Hipoteza:** Odchudzenie gorącej ścieżki `B1Frame` (`boxLong` cache 16 384 / `22 B`, `releaseOwned`/`unwindOwned` `20 B`/`23 B`, `bindFast0..3`, `leave0..4 <= 33 B`, pre-populated `enterFast`) podniesie `mix3` o `+3–6%`. Falsyfikacja: `< +1.5%` lub regresja.
- **Wyniki (balanced ABBA vs `b1-exp010-mr.jar`, `t18z`):**
  - `mix3`: `B1 = 488.8`, `A1 = 493.1`, `A2 = 490.8`, `B2 = 517.4` → **avg `492.0` vs `503.1` (`−2.2%`)**
  - `mix2`: `230.0` vs `249.7` (`−7.9%`), `mix1`: `1 596.3` vs `1 662.4` (`−4.0%`), `/chirps` p50: `10.64` vs `10.19 ms`, `youngGC`: `390` vs `451.5` (`−13.6%`), `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 8d6bc7d2`).
- **Wnioski:**
  1. Podobnie jak w `exp001`, spadek Young GC (`−13.6%`) nie przełożył się na throughput — duża tablica `Long[16384]` i pre-populated pool zwiększyły presję na cache L1/L2 pod 4 wątkami (`mix2 −7.9%`).
  2. Następny krok: szybki test falsyfikacyjny `threads=4/6/8` na `b1-exp010-mr.jar` (4 rdzenie CPU) + świeży 60-sekundowy profil JFR na `b1-exp010-mr.jar` (po `+5.9%`/`+8.1%` z `exp010`), żeby wybrać precyzyjny **`exp012`**.

---

## exp012 — `call_user_func(0..3)` Compiler Intrinsic (`786b2fdc`)
- **Data:** 2026-12-08
- **Hipoteza:** Kompilatorowy intrinsic `call_user_func(0..3)` w `B1BytecodeEmit` omijający `B1Builtin.framed`/`B1ArgFrame`/`dispatch` podniesie `mix3` o `+3–6%`. Falsyfikacja: `< +1.5%` lub brak powtarzalności.
- **Wyniki (3 pary balanced vs `b1-exp010-mr.jar`, `t18z`):**
  - R1 (`B1→A1`): `484.4` vs `485.5` (`−0.2%`)
  - R2 (`A2→B2`): `508.6` vs `482.6` (`+5.4%`)
  - R3 (`A3→B3`, tie-breaker): `493.5` vs `507.7` (`−2.8%`)
  - **3-parowa średnia:** `mix3 = 495.5` vs `491.9` (**`+0.7%`** — szum, 1/3 par wygrana), `mix2 +0.2%`, `mix1 +0.5%`, `/chirps` `10.32` vs `10.19 ms`, `diffs = 0/207`.
- **Decyzja:** **`discard`** (`git revert 786b2fdc`).
- **Kolejny krok (`exp013` — M7):** Frameless trivial setters (`$this->p = $v; return $this;`) + trivial literal/const-returning getters (`return $this->p;` już mamy; dodajemy `return <const/literal/true/false/null>;`) w `B1MethodSite` + rozszerzenie `B1IrInliner` (uderza w setki małych metod Eloquenta/Carbona/Collection w pętli per-rekord `/api/v1/chirps`).

## exp013 — `2eed27bc` — **DISCARD** (`-3.5%` mix3, `0/2` par wygranych, reverted `8b7fbe90`)
- **Hipoteza (M7):** Frameless specjalizacja trywialnych 0-arg const/literal getterów (`B1ConstGetterCallable`, 15 B) oraz 1-arg void/fluent setterów (`B1SetterCallable`) w `B1MethodSite.miss` wyeliminuje alokacje ramek dla małych metod Eloquenta/Carbona.
- **Wyniki (symetryczny ABBA na `balanced` vs `exp010`, `work-laptop`):**
  - `mix3`: **491.2 vs 508.9 req/s (`-3.5%`)** — B1=524.7, A1=500.1, A2=482.3, B2=493.1 (`A1 < B1`, `A2 < B2`, `0/2` par).
  - `mix2`: 247.1 vs 248.9 (`-0.7%`), `mix1`: 1653.5 vs 1652.0 (`+0.1%`), `/chirps` p50: 10.19 vs 10.10 ms, youngGC: 449 vs 448.5, `diffs=0/207`, `truffle=0`.
- **Wniosek:** Brak oszczędności alokacji (youngGC identyczny) przy dodatkowym koszcie polimorfizmu `B1Callable` (nowe podklasy w `B1MethodSite`). Cofnięte (`8b7fbe90`). Raport: `scratch/w5-11-exp013-bench-report.md`.

## exp014 — `133b9fa6` — **DISCARD** (`-0.5%` mix3, `1/2` par wygranych, reverted `e36389a4`)
- **Hipoteza:** Zmiana wzrostu `B1Array` z `1.5×` (min `4`) na `2×` power-of-2 (min `8`, jak Zend `HT_MIN_SIZE = 8`) zmniejszy o połowę liczbę wywołań `grow()` + `rehash()` (nr 1 alokacji w JFR dla WP 2.86 GB/30 s i Woo 1.73 GB/30 s).
- **Wyniki (symetryczny ABBA na `balanced` vs `exp010`, `work-laptop`):**
  - Laravel 13 `mix3`: **496.5 vs 499.0 req/s (`-0.5%`)** — B1=498.2, A1=485.4, A2=507.5, B2=499.7 (`1/2` par); `mix2`: `+1.1%`, `mix1`: `+0.4%`, `/chirps` p50: 10.15 vs 10.00 ms, youngGC: 445 vs 450.5, `diffs=0/207`.
  - WordPress `wp-k8` `--mode=fpm` (1 para): 27.19 vs 26.44 req/s (`+2.8%`, p50 577 vs 595 ms — w granicach szumu pojedynczej pary).
- **Wniosek:** Brak mierzalnego zysku na Laravelu (większe buforowanie tablic zrównoważyło mniejszą liczbę `grow()`). Cofnięte (`e36389a4`). Raport: `scratch/w5-11-exp014-bench-report.md`.

## exp015 — `81394fb8` — **DISCARD** (`+0.6%` mix3, `1/2` par wygranych, reverted `2ce1c60d`)
- **Hipoteza:** Uniknięcie materializacji ramki (`materializeLeaf()`) dla leaf-callerów w `callUserFuncPositional` oraz sprawdzenie `firstByte() != '\\'` zamiast `symbolKey().startsWith("\\")` przyspieszy kręgosłup `call_user_func` we wszystkich frameworkach.
- **Wyniki (symetryczny ABBA na `balanced` vs `exp010`, `work-laptop`):**
  - Laravel 13 `mix3`: **502.8 vs 499.9 req/s (`+0.6%`)** — B1=507.7, A1=492.5, A2=513.1, B2=492.0 (`1/2` par); `mix2`: `-0.1%`, `mix1`: `+0.6%`, `/chirps` p50: 10.11 vs 10.30 ms, youngGC: 450 vs 457, `diffs=0/207`.
  - WordPress `wp-k8` `--mode=freeze` (1 para): 44.16 vs 43.96 req/s (`+0.5%`, 1-VU 137.7 vs 143.5 ms).
- **Wniosek:** Kierunek pozytywny na obu aplikacjach, ale poniżej progu `keep` (`+1.5%`) i tylko `1/2` par. Cofnięte (`2ce1c60d`). Raport: `scratch/w5-11-exp015-bench-report.md`.

## exp016 — `297d80e2` — **KEEP** (`+2.6%` mix3, `+2.6%` mix2 NEW RECORD, `+1.7%` WP-freeze, `-3.0%` youngGC)
- **Hipoteza:** Dieta alokacji w 3 przekrojowych hotspotach JFR: zero-alloc `PhpNumericString.parse` dla liczb całkowitych `<= 18` cyfr (bez `new String`), zero-`ArrayList` w `B1Object.clear` (do 4 zliczanych pól w lokalnych zmiennych, 1 przelot), oraz in-place `B1Bytes.concat3` na `Tail`.
- **Wyniki (symetryczny ABBA na `balanced` vs `exp010`, `work-laptop`):**
  - Laravel 13 `mix3`: **518.1 vs 505.0 req/s (`+2.6%`)** — B1=516.7, A1=515.7, A2=520.4, B2=493.2; `mix2`: **261.8 vs 255.3 (`+2.6%`, rekord!)**, `mix1`: **1685.0 vs 1674.4 (`+0.6%`, rekord!)**, `/chirps` p50: **9.95 vs 10.00 ms**, youngGC: **441 vs 454.5 (`-3.0%`)**, `diffs=0/207`.
  - WordPress `wp-k8` `--mode=freeze`: **44.49 vs 43.75 req/s (`+1.7%`)**, p50 355 vs 359 ms, p95 **518 vs 565 ms (`-8.3%`)**.
- **Wniosek:** Czysty, przekrojowy zysk na obu frameworkach, spadek Young GC o 3%, 0 diffów. **KEEP** jako nowy baseline (`b1-exp016-mr.jar`). Raport: `scratch/w5-11-exp016-bench-report.md`.

## exp017 — `11f0f303` — **DISCARD** (`-1.2%` mix3, `0/2` par wygranych, reverted `c946d578`)
- **Hipoteza:** Bezwywołaniowe ładowanie literałów całkowitych (`-1..16` przez `getstatic`, `17..2047` przez `SMALL_LONGS[n]`) wyeliminuje wywołania `B1Frame.boxLong` (4.1% leaf CPU w WP i Woo).
- **Wyniki (symetryczny ABBA na `balanced` vs `exp016`, `work-laptop`):**
  - Laravel 13 `mix3`: **510.4 vs 516.6 req/s (`-1.2%`)** — B1=517.7, A1=506.3, A2=514.4, B2=515.4 (`0/2` par); `mix2`: `-2.3%`, `mix1`: `+1.8%`, `/chirps` p50: 10.20 vs 9.78 ms, `diffs=0/207`.
  - WordPress `wp-k8` `--mode=freeze`: 43.69 vs 44.01 req/s (`-0.7%`).
- **Wniosek:** `boxLong` dla literałów nie był głównym źródłem (C2 już zwijał stałe; główny koszt `boxLong` pochodzi z dynamicznych `long` wartości/indeksów). Cofnięte (`c946d578`). Raport: `scratch/w5-11-exp017-bench-report.md`.

## Diagnostyka Hardware Roofline (`perf stat` PMU) + Leyden AOT + 3-Way JFR (2026-12-09)
- **Pełny raport w repo:** [wiki/b1-roofline-diagnosis.md](../wiki/b1-roofline-diagnosis.md).
- **JDK 28 Leyden AOT Cache (`b1-exp016-mr.jar`):** start `-19%` (Laravel) / `-26.7%` (WP freeze), peak RAM `-3%`, ale steady-state `-3.9%` (`494.7 vs 514.9`) / `-2.8%` (WP) — wyłączone w peak bench.
- **Hardware Roofline (`perf stat -C 0-3`, Core Ultra 5 135U, `balanced`, `exp016`):**
  - B1 ma już **wyższe IPC** (`1.78` vs `1.29` FPM / `1.43` FrankenPHP na `mix2`; `1.59` vs `1.15`/`1.32` na `mix3`; `1.20` vs `0.95` na WP), **niższe branch-miss** (`0.46%` vs `1.12%`/`0.65%`) i **mniejszy Backend stall** (`6–7%` vs `15–22%`); CodeCache zdrowy (`51/256 MB`, `0` flushów, `1` inwalidacja).
  - Cała strata to **`1.55–2.68×` więcej `Minst/req`** (`106M vs 56.7M/49.8M` `mix2`; `46.5M vs 29.9M/22.3M` `mix3`; `530M vs 198M` WP) + **`37–45%` Frontend Bound (`L1i MPKI 30–38` vs `14–26`)**.
  - **Zasada dla `exp018+`:** ciąć jednocześnie `Minst/req` i rozmiar bajtkodu (`L1i MPKI`) — przede wszystkim elizja zbędnego RC (`retain`/`release`/`unwind`, ~11% leaf) i boxingu (`boxLong`/array) w kompilatorze `B1Analysis`/`B1BytecodeEmit`.

## Przegląd 2×2 redukcji instrukcji: B1 vs `php-truffle` (Neon XHigh × Fable 5.2, 2026-12-09)
- **Pełna synteza w repo:** [wiki/b1-truffle-minst-review.md](../wiki/b1-truffle-minst-review.md).
- **Kluczowe ustalenia:**
  - **B1:** konsensus na płaskie tablice per-context (`constantSites[]`, `classSites[]`), dietę prologu/bind `Mode.JVM_LOCAL` oraz ścisły zakaz powiększania kodu (`L1i`). Fable wykrył ślepy punkt JFR (hidden classes zwijane w `forwardFixed` → **Krok 0 z `-Db1.profileClasses=true`** + pomiar udziału `Mode.FRAME` w WP + test flagi `dontinline`). Neon wykrył 3 konkretne bugi runtime/analizy (`B1Object.drop()` `gcState >= 0`, `B1Array.dimBytes()` bez `ctx.lastArray`, `B1Analysis.scalar()` bez `int`/`string`/`bool` i `\builtin`) → **`exp018`**.
  - **`php-truffle`:** jednogłośny werdykt — nawet po 7 dużych optymalizacjach (`--mode=worker`/`freeze`, `ARG_CONTEXT`, D17 elizja, Issue 103 `exit`, `strict_types=1` stack-walk) sufit to `~300–400 req/s` Laravel worker przy `2–3×` wyższym RAM. **B1 pozostaje głównym silnikiem do inwestycji.**

## Krok 0 — Diagnostyka `-Db1.profileClasses=true`, `Mode.FRAME` WP, test `dontinline` i weryfikacja C2 (2026-12-09)
- **Laravel (`-Db1.profileClasses=true`):** ślepy punkt JFR potwierdzony (`forwardFixed`/`forwardPackedTarget` znikły z Top-30). Prawdziwy rozkład leaf CPU: **B1 runtime `65%`** (`~11%` RC/ownership, `~9%` lookup metod/właściwości/stałych/funkcji), JDK/HTTP `16–17%`, `php-core` `6–8%`, ciała `run` `~11%`, chunkowany `Mode.FRAME` `~0%`, `Mode.LEAF` `~0%`. Pojedyncza metoda PHP `Carbon\Traits\Date::isoFormat` = **`24.3%` `mix2`** (`18.2%` `mix3`), ścieżka Carbon ~40% `mix2`. `CodeHeap` `51/256 MB` (`13.6 MB` not-entrant).
- **WordPress `--mode=freeze` (`-XX:+ShowHiddenFrames`; `-Db1.profileClasses=true` wywala się na `@anonymous` w `B1ClassFileEmitter:186`):** **`39.9%`** innermost frames pod chunkowanym **`Mode.FRAME`**, `53.8%` `run`, `2.1%` `Mode.LEAF`; leaf CPU to **`74%` B1 runtime** (`boxLong` `4.09%`, `retain` `2.65%`, `releaseOwned` `2.42%`, `releaseOther` `2.41%`, `unboxRef` `1.87%`, `B1PropSite` `2.26%`, `B1Bytes.equals` `1.70%`, `positionBytesFast` `1.52%`, `bindFastFixed` `1.51%`, `scanBytes` `1.24%`).
- **Fable L4 (`-XX:CompileCommand=dontinline` na 10 helperów B1, 4 przeplatane rundy):** **DISCARD** — `mix2 −11.4%`, `mix3 −10.5%`, `Minst/req +17%`, `CodeCache +22 MB` mimo `L1i MPKI −17%` i `FE −4 pkt`.
- **Weryfikacja C2 (`-XX:+PrintCompilation`):** `Date::isoFormat` (`7 423 B < 8000`) **nie** jest zablokowany przed C2 — wchodzi na Tier 4 w `11.3 s` (zużywa `~5 s` wątku C2; całość rozgrzewki Laravela to `77.2 s` CPU C2 na `3 870` metod). Flagi `-XX:-DontCompileHugeMethods -XX:MaxNodeLimit=250000` dały **`0`** zysku. Jedyne realne skipy to 3 duże metody w C1 Tier-3 (`out of virtual registers in linear scan`: `addCastAttributesToArray` 5.7 KB, `doMatch` 6.5 KB, `match` 6.4 KB). Raport: `scratch/w5-11-step0-profileclasses-report.md`.

## exp018 — `3ef3489c` — **DISCARD** (`+1.4%` mix3, `−0.4%` mix2, `Minst/req +0.3..+1.0%`, reverted `e7147134`)
- **Hipoteza:** Trzy chirurgiczne poprawki gorących ścieżek — (1) pominięcie `dropNonZero` w `B1Object.drop()` dla obiektów ze stemplem skalarnym (`gcState >= 0`) + oznaczenie kluczy `WeakMap` przy `registerMap`, (2) cache `ctx.lastArray`/`lastKey` w `B1Array.dimBytes()` + `sameKey()` + `sealedKey()` (po review Neona R0, który złapał P1 na wzroście `sealed()` `32→39 B` i haszowaniu wartości DB), (3) klucze `foreach` w `scalarCvs` dla tablic dowiedzionych statycznie — obniżą `Minst/req` na obu aplikacjach i podniosą `mix3` o `>= +1.5%`.
- **Wyniki (symetryczny ABBA + S1 na `balanced` vs `exp016`, `work-laptop`, JDK 28 + `perf stat -C 0-3`):**
  - Laravel 13 `mix3`: `517.0` vs `510.0 req/s` (`+1.4%`, 2/2 par: `512.7` vs `510.4`, `521.2` vs `509.5`, S1 `521.8`); `mix2`: `254.4` vs `255.4` (`−0.4%`, 1/2); `mix1`: `1646.9` vs `1660.0` (`−0.8%`, 1/2); `/chirps` p50: `10.37` vs `10.20 ms`; `youngGC/1k`: `10.94` vs `10.95`; `CodeCache`: `43–51 MB` vs `41 MB`; `diffs = 0/207`.
  - **PMU Laravel (`perf stat -C 0-3`):** **`Minst/req` NIE spadło** — `mix2` `106.2` vs `105.1` (`+1.0%`), `mix3` `46.5` vs `46.3` (`+0.3%`); drobny zysk na `mix3` wynikał wyłącznie z `L1i MPKI −6..−10%` / `IPC +3–4%` (przypadkowy layout kodu przy większym `CodeCache`).
  - WordPress `GET /` `--mode=freeze` (1 para): `36.3` vs `35.7 req/s` (`+1.7%`), p50 `429` vs `435 ms`, `L1i MPKI 29.1` vs `31.8`, `gcRoots = 0`, `restarts = 0`, warm `0/5` diffów (1× cold `cat1` tie-order).
- **Wniosek:** Brak redukcji instrukcji (`Minst/req +0.3..+1.0%`), `mix2 −0.4%`, `mix1 −0.8%`, `mix3 +1.4%` poniżej progu `keep` (`+1.5%`) przy wzroście `CodeCache`. Cofnięte (`e7147134`), baseline nadal **`exp016` (`b1-exp016-mr.jar`)**. Raport: `scratch/w5-11-exp018-bench-report.md`.

## Kalibracja Protokołu v2 — Faza 1 i 2a (`A1`, `A2`, `A4`, `A5`, `A6`, `A10`, 2026-12-09)
- **Zatwierdzony protokół:** [PROTOCOL.md](PROTOCOL.md) (`85fffa55`), na bazie niezależnego audytu Neon XHigh + Claude Fable 5.2 (`scratch/review-assumptions-neon.md`, `scratch/review-assumptions-fable.md`).
- **Faza 1 (`scratch/w5-11-v2-calib-phase1-report.md`):**
  - **`[M]` `A4` (re-mining JFR Kroku 0):** zdeduplikowany sufit `exp019` = **`13.74%` Laravel `mix2`** (`856/6 229`), **`13.11%` `mix3`** (`763/5 821`), **`2.50%` WP** (`153/6 109`); w tym `static*` `5.23%`, `Frame.check*` `3.63%`, `Types.accept` `3.36%`, `constant` `1.75%`, `classConstant*` `1.38%`, `instanceOf*` `1.24%`.
  - **`[M]` `A5-diag` (`PrintInlining`):** w `Date__isoFormat::run` (`7 423 B`) **`203/231`** porażek inliningu to `'size > DesiredMethodLimit'` (`0` `NodeCountInliningCutoff`), głównie `releaseOwned` (`57×`), `retain` (`15×`), `unwindOwned` (`13×`), `read` (`13×`). Ten sam sufit trafia `Date__get`, `hashFromTrace`, `withoutRecursion`.
  - **`[M]` `A6` + `A10`:** w harnessie v2 (`fixed-N`, deterministyczny `mix3` bez `Math.random()`, PID-scoped `perf stat`) pokrycie PMU = **`100%`**, workery PHP = **`99.5–99.8%` `instructions:u`** (GC `0.2%`, C2 `<= 0.22%`).
- **Faza 2a (`scratch/w5-11-v2-calib-phase2a-report.md`):**
  - **`[M]` `A1` (A/A `exp016` vs `exp016`, `8/8` okien VALID, `n=2/ramię`):** `SE_M = 0.35%` (`mix2`) / `0.38%` (`mix3`) → **`θ_M = 1.06% / 1.13%`**; `SE_C = 8.75%` (`mix2`, nieużyteczne) / `1.21%` (`mix3` → **`θ_C = 2.42%`**), `SE_R = 16.3% / 2.4%`.
  - **`[M]` `A2` (Kotwica `exp000` [`w510f2` @ `c112f0a5`] → `exp016`, fast-mode orientacyjny):** **`Minst_u/req −9.4%` (`mix2`) / `−8.8%` (`mix3`)**, **`Mcyc/req −8.2%`**, **`mix3 req/s +8.2%`** (`451.1 → 488.0`). Potwierdza efekt Winner's Curse vs wcześniejsze zaksięgowane `+22.7%`.
  - **`[M]` `A5-3a/3c` (`-XX:-ClipInlining` oraz `-XX:-ClipInlining -XX:FreqInlineSize=325`, fast-mode):** tnie `Minst_u/req` o **`−3.9%` / `−4.1%`**, ale `L1i MPKI` rośnie **`+11%`** (`IPC −4.0%`), więc `Mcyc/req` (`+0.2%`) i `req/s` (`0.0..+0.2%`) są płaskie → brak zysku z samej flagi (`[H]` duplikacja helperów RC kasuje zysk przez L1i; trzeba wywołania usuwać, nie inlinować).

## exp019 — `74be975d` (`exp/exp019` → `exp/w5-11-bank`) — **BANK** (`Minst_u/req −4.41%` mix2 / `−4.29%` mix3, `Mcyc −4.47%`, `mix3 req/s +4.47%` peak `541.4`)
- **Hipoteza (Protokół v2, `A4` sufit `13.74%` mix2 / `13.11%` mix3):** Kompaktowe płaskie tablice per-context indeksowane gęstymi ID w `B1Symbols` (`constantSites[]`, `classConstSites[]`, `staticSites[]`, `classSites[]` w `instanceOfAt` + `admitsDeclared`, `typeSites[]` z pre-parsowanym `B1Types.Parsed`), cache zamrożonego `ClassDef.nameBytes` oraz odchudzone `prepareStatic` (`29→17 B`) — przy jednokrotnym lookupie na ścieżce miss (poprawki R1 po review Neona `0 P0 / 0 P1`), zero nowych podklas `B1Callable` i zero condy PIC-ów — zetną `Minst_u/req` o `>= θ_M (1.13%)` bez regresji `Mcyc/req` (`<= +2.42%`), `CodeCache` ani WP `freeze` (`<= +1.5%`).
- **Wyniki (Protokół v2, `ABBA + BAAB` `4` launche/ramię na Laravel, `16/16` okien VALID, `100%` PMU, `0/207` diffów, `gcRoots=0`; `ABBA` `2` launche/ramię na WP `freeze`; `scratch/w5-11-exp019-bench-v2-report.md`):**
  - **`[M]` Laravel `mix2` (`N=4000`):** `Minst_u/req = 100.36 vs 104.99` (**`−4.41%` `[-5.63, -3.19]`**, `~4× θ_M`), `Mcyc/req = 56.34 vs 59.28` (**`−4.96%`**), `req/s = 264.0 vs 253.0` (`+4.34%`, peak `268.9`), `L1i MPKI = 32.0 vs 32.6`, `CodeCache = 72.0 vs 71.5 MB`.
  - **`[M]` Laravel `mix3` (`N=8000`):** `Minst_u/req = 44.32 vs 46.31` (**`−4.29%` `[-5.43, -3.15]`**, `~3.8× θ_M`), `Mcyc/req = 28.34 vs 29.67` (**`−4.47%` `[-9.63, +0.68]`**), `req/s = 532.3 vs 509.5` (**`+4.47%`**, peak **`541.4`**), `L1i MPKI = 40.3 vs 40.5`, `diffs = 0/207`, `serverErrors = 0`, `workerRestarts = 0`, `gcRoots = 0`.
  - **`[M]` WordPress `GET /` `--mode=freeze` (`N=1200`, orientacyjny — `dPhpNmethods = 13–16` vs `10`):** `Minst_u/req = 503.6 vs 509.9` (**`−1.23%` `[-4.83, +2.37]`**), `Mcyc/req −0.53%`, `req/s +0.46%`, `CodeCache 120.5 vs 120.5 MB`, `gcRoots = 0`, `workerRestarts = 0`, `serverErrors = 0` (`cat1` tie-order wystąpił na obu `exp016` i `exp019`).
- **Decyzja:** **`BANK`** na gałęzi integracyjnej **`exp/w5-11-bank`** (`74be975d`); `main` pozostaje na potwierdzonym baseline `exp016` do czasu Stack Confirmation po 3–5 zbankowanych kandydatach.
- **Wniosek:** `[M]` Zysk `−4.3..−4.4%` instrukcji przy płaskim `CodeCache` (`+0.5 MB`) i płaskim/lepszym `L1i` przełożył się 1:1 na `−4.5%` cykli i `+4.5%` `req/s`, potwierdzając zasadę „usuwać pracę bez pompowania kodu” (w przeciwieństwie do `-XX:-ClipInlining`, gdzie `−4%` instrukcji zjadło `+11%` `L1i`). `[H]` Usunięto ok. `1/3` zmierzonego sufitu `A4` (`13.1–13.7%`).

## Diagnostyka post-`exp019` (`A4-dump`, `A7`, `A8`, `A9`, 2026-12-09)
- **Raport:** `scratch/w5-11-post-exp019-diag-report.md` (`b1-exp019-mr.jar` @ `74be975d`).
- **`[M]` `A7` (`perf record -e cpu_core/instructions/u` + `Compiler.perfmap`, `98.3–98.8%` rozwiązanych symboli):**
  - Po `exp019` `String.equals`, `StringLatin1.equals`, `HashMap.getNode` i `MethodMap.get` spadły do **`~0%`** na obu aplikacjach.
  - Top pozostałe hotspoty Laravel `mix2`: `Compiled80` (`7.76%`), `B1Builtin.framed` (`2.52%`), `PcreCore.match` (`2.39%`), `B1ArrayBuiltins.search` (`2.29%`), `RC.staticPropertyOf` (`1.84%`), `B1Object.releaseOther` (`1.54%`), `B1Frame.checkFast` (`1.15%`), `B1ClassRuntime.reference` (`1.10%`), `B1Frame.unwindOwned` (`1.09%`), `releaseOwned` (`1.05%`), `B1Types.matches` (`0.99%`), `RC.staticMethodOf` (`0.91%`).
  - Top WP `GET /` freeze: `B1Frame.unwindOwned` (`5.11%` self / `6.19%` incl), `B1PropSite` (`7.20%` incl / `slotOfSlow` `3.14%`), `B1Array.*` (`15.3%` incl).
  - **`[M]` `I8` (reset freeze WP):** `restoreBootstrap` (`0.87%` incl) + `endRequest` (`0.75%` incl) = **`~1.6%`** `instructions:u` — reset bootstrapu nie jest głównym wąskim gardłem WP.
- **`[M]` `A8` (`2w` na fizycznych P-core'ach `0,2` vs `4w` SMT `0–3`):** `2w` osiąga `IPC 2.73` (`mix2`) / `2.40` (`mix3`), ale `L1i MPKI` (`40 vs 32`) i `FE-bound` (`40–45% vs 36–42%`) nie spadają bez SMT → `L1i`/FE wynika z footprintu kodu B1, nie z SMT.
- **`[M]` `A9` (WP `-Xmx1g` vs `512m`, 1 para):** young GC `1 785 → 909` (`5.6 s → 3.1 s`, `0.44 ms/req`), ale `Mcyc −0.5%`, `req/s +0.8%` kosztem `+557 MiB` RAM → GC nie jest limitem.

## exp020 — `9529f776` (`exp/exp020` → `exp/w5-11-bank`) — **BANK** (`Minst_u/req −2.82%` mix2 / `−3.01%` mix3, `Mcyc −4.67%`, `mix3 req/s +4.73%` → `555.0` avg / `562.5` peak)
- **Preregistracja (Protokół v2 `G1–G8`, `scratch/exp020-prereg.md`):** celowała w zmierzone w `A7` **`5.99%` self `instructions:u`** (`RC.staticPropertyOf 1.84%`, `B1ClassRuntime.reference 1.10%`, `RC.staticMethodOf 0.91%`, `B1Frame.checkFast 1.15%`, `B1Types.matches 0.99%`): (1) per-context `staticPropSites[]` (`28 B` entry points, inwalidacja `=&`, respektowanie asymmetric visibility, `gcRoots=0`), (2) rozszerzenie tablic na compile-time stałe `self::`/`parent::` (non-trait, non-anonymous, non-closure), (3) bitmaska O(1) `exactMask` + `singleClassSym` w `B1Types.Parsed` (ze strażnikiem `exact != 0` z R1 review Neona `0 P0 / 0 P1`), (4) odchudzony wrapper `B1Frame.checkFast` (`315 B → 34 B`) z zachowaniem `holdUnchecked` (D17). Implementacja: Opus 5.5 xhigh (`claude-work`), review: Neon XHigh (`PASS`).
- **Wyniki (Protokół v2, `ABBA + BAAB` `4` launche/ramię vs `exp019` `74be975d`, `15/16` okien VALID, `100%` PMU, `0/207` diffów, `gcRoots=0`; `scratch/w5-11-exp020-bench-v2-report.md`):**
  - **`[M]` Laravel `mix2` (`N=4000`):** `Minst_u/req = 98.29 vs 101.14` (**`−2.82%` `[-3.45, -2.18]`**, poniżej `100 Minst/req`!), `Mcyc/req = 54.84 vs 57.70` (**`−4.96%` `[-8.77, -1.15]`**), `req/s = 276.6 vs 263.7` (**`+4.88%` `[+0.16, +9.60]`**, peak `280.2`), `L1i MPKI = 31.8 vs 34.7`, `CodeCache = 71.75 vs 71.25 MB`.
  - **`[M]` Laravel `mix3` (`N=8000`):** `Minst_u/req = 43.39 vs 44.73` (**`−3.01%` `[-3.76, -2.26]`**; bez 1 nieważnego okna `L1-B` `−2.86%`), `Mcyc/req = 27.59 vs 28.94` (**`−4.67%` `[-7.69, -1.64]`**), `req/s = 555.0 vs 530.0` (**`+4.73%` `[+1.04, +8.41]`**, peak **`562.5 req/s`** na `balanced`!), `L1i MPKI = 39.4 vs 41.9`, `diffs = 0/207`, `serverErrors = 0`, `workerRestarts = 0`, `gcRoots = 0`.
  - **`[M]` WordPress `GET /` `--mode=freeze` (`N=1200`, orientacyjny — `dPhpNmethods 13–17`):** `Minst_u/req −0.37% [-3.30, +2.55]`, `Mcyc +0.30%`, `R −0.18%`, `CodeCache +0.4%`, `gcRoots = 0`, `workerRestarts = 0`, `serverErrors = 0`.
- **Decyzja:** **`BANK`** na gałęzi integracyjnej **`exp/w5-11-bank`** (`9529f776`, 2 zbankowane kandydaty: `exp019 + exp020` = łącznie ~`−7.1%` `Minst_u/req` i ~`+9.4%` `mix3 req/s` vs `exp016`, `main` nadal na `exp016` do czasu Stack Confirmation).
- **Wniosek:** `[M]` Usunięto ~połowę zmierzonego w `A7` bloku `5.99%` self przy płaskim `CodeCache` (`+0.5 MB`), schodząc poniżej `100 Minst/req` na `mix2` (`98.29`) i dobijając do `555.0 req/s` średnio (`562.5` szczyt) na `mix3` (`balanced`, `93–95%` PHP-FPM `594.5`). Poprawiono też lukę parytetu `callable|string` (brak autoloadu).

---

### `exp021` — Statyczne `byRef(i)==false` dla globalnych builtinów (`B1BuiltinRegistry`) — **BANK** (2026-12-20)

- **Cel / preregistracja:** `bench/b1-instructions/exp1/prereg-exp021-builtin-byval.md`. Usunięcie fałszywego `boxable` oraz gałęzi `hasByRef`/`byRef` dla argumentów `bindVariable` globalnych funkcji wbudowanych (`B1Analysis.staticGlobalBuiltin` + `Uses` + `refinedTemps` + `B1BytecodeEmit.sendAndStoreByValue`, 62+/10- LOC).
- **Wpływ statyczny (`wp-includes`, 1 179 plików / 10 256 funkcji):** `[M]` bajtkod `−753,7 KB (−3,76%)`, `hasByRef −25,8%`, `B1Frame.read/quiet −16,0%`, `B1Frame.store −21,6%`, `boxable −17,7%`, `scalarCvs +18,5%`, `arrayCvs +48,3%`, `longCvs +9,1%`.
- **Pomiar PMU (ThinkPad `balanced`, baza `exp020` @ `9529f776` [`8e4f18db`] vs `exp020+exp021` [`8d72df40`], harness `v3` H2 `--per-thread` 4 wątki `b1-http`, ścisłe H3 `d_compiles<=10`, H6 po powtórce `R1-B + R2-A`):**
  - `[M]` **WordPress `GET /` (`freeze`, 8 slotów `R1/R2 + L3..L8`, 4/4 pary zgodne, `home-w2`):** `M_w` **−2,914%** (`484,18 → 470,07 Minst_u/req`, `−14,11 M/req`, 95% CI *t* `[−4,24%; −1,58%]`), `C` **−3,547%** (`403,36 → 389,06 Mcyc/req`, 95% CI `[−5,86%; −1,17%]`), `R` **+3,757%** (`38,75 → 40,21 req/s`, 95% CI `[+0,46%; +7,15%]`), `VmHWM` (`peak_mib`) `+2,94%` vs sparowany `R1-B` (`1 034,7 → 1 065,1 MiB`, `< +10%`), `CodeCache` `119,0 → 117,25 MB`, `0` błędów/`gcRoots`.
  - `[M]` **Kalibracja A/A WP `v3` (H10, 3 ważne `home-w2`):** `SE_M = 0,08%` (`0,27%` z `L1`), `θ_M <= 0,82%`, `θ_C = 1,70%`.
  - `[M]` **Kontrola Laravel (`E21`, orientacyjna, `207/207` URL 0 diff, `gcRoots=0`):** płasko (`mix2` `M +0,48%`, `mix3` `M +0,46%` — kod Laravela używa `namespacedFunction`).
  - `[M]` **LogCompilation (aktywne C2 `Compiled*.run`, level 4, stan 0, bez OSR: `668` vs `660`):** wzrost inliningu `releaseOwned` `60,49% → 62,02%`, `retain` `63,84% → 65,85%`, `unwindOwned` `0% → 21,38%`; `read` `3 225 → 2 525`. W `WP_Hook::apply_filters` główną odmową jest `NodeCountInliningCutoff` (zero `DesiredMethodLimit`). `[H]` Udział efektu inliningu w `−14,11 M` wymagałby osobnego rozbicia „emit-only vs pełne 021”.
- **Testy i ograniczenia:** `[M]` Surefire na `exp020+exp021`: `php-core` `60/60`, `php-b1` `716 PASS / 7 skipped / 0 fail` (w tym `Exp021BuiltinByValTest` `6/6` z P0-C `coldBranch*`, `B1LintTest` `16/16`, `WeekTwoBenchParityTest` `14/14` oraz osobno zweryfikowany `W3LifecycleTest.gate1KernelsGivePhpResults`). Ograniczenia: 1 ważne okno/slot (`home-w2`), A/A na 3 ważnych `home-w2`, Laravel orientacyjny; wynik całego stosu do potwierdzenia osobno wg `PROTOCOL.md`. Werdykt niezależnie potwierdzony przez codex (`t1j7`): **BANK**.
