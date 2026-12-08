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
