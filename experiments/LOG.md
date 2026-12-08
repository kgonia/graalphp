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
