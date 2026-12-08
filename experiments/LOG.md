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
