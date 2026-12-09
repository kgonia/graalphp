# W5-11 Autoresearch Protocol v2 (Anti-False-Signal Edition)

> **Zaktualizowano 2026-12-09** na podstawie niezależnego podwójnego audytu metodologii (Neon XHigh + Claude Fable 5.2), który wykazał, że stara bramka `mix3 req/s >= +1.5%` na `n=2` miała `SE ≈ 2.5%` (`0.6 SE` → ~20–30% fałszywych `KEEP` i efekt Winner's Curse ~2×) oraz wyeliminował mity konfiguracyjne (`J28-A` już używa `ParallelGC`, CPU `0–3` na 135U to `2 P-core × 2 SMT`, `FreqInlineSize=500`).

**Cele kampanii:**
1. **Kamień milowy 1 (Laravel 13 P1):** Pobić **PHP-FPM 8.5 + Tracing JIT + nginx** (`594.5 req/s` `mix3` / `360 req/s` `mix2` na `balanced`, `0/207` diffów, `0` Truffle loads).
2. **Kamień milowy 2 (WordPress `GET /` `--mode=freeze`):** Pobić **PHP-FPM 8.5** (`76.4 req/s`, `198 Minst/req`, `0` diffów, `gcRoots = 0`).
3. **Kamień milowy 3 (FrankenPHP worker):** Zbliżyć się do i pobić **FrankenPHP** (`915 req/s` `mix3` / `452 req/s` `mix2`, `22.3 / 49.8 Minst/req`) — uwaga: wymaga zmian strukturalnych (protokół wywołań/RC, `Mode.FRAME`, lazy freeze, docelowo model wartości), nie samych mikropoprawek.

---

## 1. Zamrożony benchmark i topologia (Fakty, bez mitów)
- **Maszyna:** `work-laptop`, Intel Core Ultra 5 135U: **CPUs 0–3 = 2 fizyczne P-core'y × 2 wątki SMT** (wspólne 64 KB L1i / DSB na parę), CPUs 4–7 MariaDB 11.4, CPUs 8–11 k6.
- **Workloady (oba zawsze raportowane; nigdy nie mieszać trybów `worker` i `freeze` na jednej skali!):**
  - **Laravel 13 (`--mode=worker`):** `/chirps` (`mix2`, `N = 8 000` iteracji) + `mix3` (`N = 16 000` iteracji na deterministycznej sekwencji URL — uwaga: `mix3` to w `91%` instrukcji `/chirps`!).
  - **WordPress (`--mode=freeze`):** `GET /` (`N = 1 200` iteracji; w analizie osobno rozbijać `restoreBootstrap + endRequest` vs wykonanie PHP).
- **Flagi JVM (`J28-A`, stan obecny — do re-kalibracji w teście `A5/A9`):**
  `--enable-preview -Xms512m -Xmx512m -XX:+AlwaysPreTouch -XX:MetaspaceSize=192m -XX:+UseCompactObjectHeaders -XX:+UseParallelGC -XX:NewRatio=1 -XX:ReservedCodeCacheSize=256m -XX:FreqInlineSize=500 -XX:MaxInlineLevel=15 -XX:+UseTransparentHugePages -Dsun.net.httpserver.nodelay=true`
  *(Uwaga: `--enable-preview` na JDK 28-ea+20 włącza JEP 543 `StructuredTaskScope`, NIE Valhalla; GC to `ParallelGC`, NIE `G1GC`.)*
- **Profil zasilania:** `balanced` (stały przed i po sesji).

---

## 2. Bramka przed implementacją (`expNNN-prereg.md` — OBOWIĄZKOWA przed uruchomieniem Opusa)

Żaden agent implementujący nie startuje bez zapisanego dokumentu preregistracji zawierającego **wszystkie 8 punktów (G1–G8)** (zgodność dwóch modeli czytających kod **NIE** jest dowodem dla G1–G5!):

| # | Wymóg | Co eliminuje |
|---|---|---|
| **G1** | **Dowód stanu HEAD:** test, wynik `javap` albo licznik pokazujący, że problem faktycznie istnieje dziś na `HEAD`. | FS-4 (poprawianie już naprawionego) |
| **G2** | **Frekwencja dynamiczna:** zmierzona liczba wykonań / request na Laravel `/chirps` i WP `GET /`. | I9 (zgadywanie z czytania kodu) |
| **G3** | **Hit-rate i koszt *miss*:** dla każdego cache'a / fast-pathu zmierzony `% hit` vs `% miss` oraz koszt ścieżki *miss* (`<= stary koszt + ε`). | Pułapki `exp018` (`lastArray`) i `exp019` (double-lookup) |
| **G4** | **Budżet `ΔM`:** wyliczone `Δinstructions/req = Σ freq × (old − new_weighted)`. Jeśli oczekiwany efekt `< 3 × SE_M`, nie implementujemy lub przeprojektowujemy. | Pułapka małych kroków / szumu |
| **G5** | **Atrybucja w jednostce bramki:** docelowe symbole widoczne z oczekiwanym udziałem w profilu instrukcji (`perf record -e instructions:u` + `Compiler.perfmap` lub reverse call-tree JFR/async-profiler). | FS-2 (ślepy punkt JFR) |
| **G6** | **Falsyfikator zapisany przed buildem:** który licznik ma się ruszyć, o ile i jaki wynik obala hipotezę. | FS-8 / FS-10 (dopisywanie historii po fakcie) |
| **G7** | **Budżet rozmiaru i inliningu:** rozmiary bajtkodu przed/po, wpływ na `CodeCache` i obserwacja `PrintInlining` na gorących metodach generowanych *(zastępuje sztywny dogmat `<= 35 B` na gorących wywołaniach, które używają `FreqInlineSize`)*. | E2/E4 (błędne założenia o C2) |
| **G8** | **Jedna hipoteza:** poprawki poprawności/parytetu idą w **osobnym commicie**, niezależnym od werdyktu wydajnościowego. | Cofanie poprawnych bugfixów przy `discard` |

---

## 3. Higiena pomiaru, PMU i diagnostyki (H1–H11)

- **H1 — Dokładny mianownik (ZAKAZ `rate × time`):** k6 wykonuje stałą liczbę iteracji `N` na deterministycznej sekwencji URL; `perf stat` obejmuje całe okno `N` iteracji; weryfikujemy `http_req_failed == 0`, `serverErrors == 0`, `workerRestarts == 0`, `http_reqs.count == N` (i zgodność z licznikiem serwera).
- **H2 — Zakres procesu i rozbicie wątków:** liczymy PID/cgroup serwera (nie samo `-C 0-3`), osobno `instructions:u` i `:k`, z rozbiciem `--per-thread` (workery PHP vs C2 vs GC vs HTTP). Metryką bramkową `M` są **`instructions:u / req` wątków workerów**.
- **H3 — Udowodniony stan ustalony:** przed oknem pomiarowym `jcmd <pid> Compiler.queue` puste i `< 5` nowych kompilacji w ciągu 15 s; logujemy `compiles_before/after`, `deopts_before/after` i `CodeCache` przed/po. Okno z `Δcompiles > 10`, `Δdeopts > 2` lub `> 2%` instrukcji w wątkach JIT jest **nieważne**.
- **H4 — Zero multipleksowania w oknie bramkowym:** maks. 4 zdarzenia programowalne + stałe (`instructions:u`, `cycles`, `L1-icache-load-misses`, `branch-misses`, pokrycie `>= 95%`). `--topdown` idzie w osobnym przebiegu.
- **H5 — Manifest i zakaz nadpisywania:** w skryptach `set -euo pipefail`, `set -o noclobber`, unikalny katalog na każdy slot (`B1`, `A1`, `A2`, `B2`, `A3`, `B3`, `B4`, `A4`); manifest zapisuje `sha256` JAR-a, commit, flagi JVM, profil zasilania, średnie MHz/W/°C (`turbostat`). Nigdy nie łatamy zepsutego ABBA pojedynczym przebiegiem `S1`!
- **H6 — Bramka termiczna:** start slotu dopiero poniżej progu temperatury pakietu; slot ze średnim MHz odbiegającym `> 2%` od mediany sesji powtarzany wraz z parą.
- **H7 — Żadnego twierdzenia o JIT bez logu:** `PrintCompilation`, `PrintInlining` lub pełny `jcmd Compiler.codelist`. Brak wpisu w obciętym Top-100 `CodeHeap_Analytics` niczego nie dowodzi.
- **H8 — Nazwane ramki na obu aplikacjach:** naprawić sanityzację `owner()` w `B1ClassFileEmitter` dla `-Db1.profileClasses=true` na WordPressie; przy każdym procencie JFR podawać mianownik.
- **H9 — Fakty `[M]` vs Hipotezy `[H]`:** każde zdanie we wnioskach `LOG.md` oznaczone `[M]` (zmierzone + ścieżka artefaktu) albo `[H]` (hipoteza — **nie może** być podstawą nowej reguły projektowej!).
- **H10 — Kalibracja A/A:** `baseline` vs `baseline` pod pełnym protokołem (po zmianie harnessu/OS/JDK i co najmniej co tydzień) — publikuje zmierzone **`SE_M`**, **`SE_C`**, **`SE_R`**.
- **H11 — Kontrola layoutu (null-perturbation):** pomiar baseline vs baseline + semantycznie pusta zmiana w klasie runtime wyznacza amplitudę „szczęścia layoutowego” na `C`; żaden zysk wyłącznie na `C` mniejszy od tej kontroli nie jest `KEEP`.

---

## 4. Macierz decyzji, Banking i Cotygodniowa Kotwica

**Metryki:**
- **`M`** = `instructions:u / req` wątków workerów (dokładne `N`, H1–H2) — metryka mechanizmu.
- **`C`** = `cycles / req` procesu serwera — metryka kosztu CPU.
- **`R`** = `req/s` (surowe i znormalizowane GHz) — metryka potwierdzenia stosu.
- **`S` / `L`** = `CodeCache` + bajty natywne Top-20 metod / `L1i MPKI`.

**Plan pomiarowy:** **4 uruchomienia na ramię (`ABBA` + `BAAB`)**, po 2 okna `fixed-N` na uruchomienie (w strefie szarej jedno rozszerzenie do 8/ramię, potem ostateczna decyzja). Raportujemy estymację efektu i przedział ufności (koniec z samym „2/2 par”).

**Progi z najnowszej kalibracji A/A (H10):**
`θ_M = max(0.5%, 3 × SE_M)` | `θ_C = max(1.0%, 2 × SE_C)`

| `M` (instrukcje/req) | `C` (cykle/req) | Decyzja |
|---|---|---|
| spadek `>= θ_M` | spadek lub płasko | **BANK** jako kandydat na gałąź integracyjną (przy spełnionych guardrails poprawności) |
| spadek `>= θ_M` | wzrost `>= θ_C` | **HOLD** — regresja footprintu/L1i: sprawdzić `S`, `L` i `PrintInlining`, poprawić albo `DISCARD` |
| płasko | spadek `>= θ_C` | **JESZCZE NIE KEEP** — kandydat layoutowy: +4 uruchomienia i porównanie z kontrolą `H11`; `KEEP` tylko jeśli przekracza rozrzut `H11` z udokumentowanym mechanizmem `S`/`L` |
| płasko | płasko | **DISCARD** (chyba że upraszcza/usuwa kod) |
| wzrost `>= θ_M` | dowolne | **DISCARD** (chyba że G6 jawnie przewidywało zysk na `C` i spełnia wiersz powyżej) |

**Rozwiązanie pułapki małych kroków (Banking → Stack Confirmation):**
1. Kandydat z czystym dowodem mechanizmu na `M` trafia do **banku** (gałąź integracyjna), nie bezpośrednio jako nowy potwierdzony baseline.
2. Co **3–5 kandydatów** (lub co tydzień) potwierdzamy cały stos vs ostatni potwierdzony baseline na **`C` i `R`** (`>= 6` uruchomień/ramię). Dopiero wynik potwierdzenia stosu wchodzi do oficjalnego skumulowanego postępu!
3. Jeśli stos nie dowiezie sumy efektów, *leave-one-out* na `M` szybko wskazuje winowajcę.

**Kotwica tygodniowa (zabija Winner's Curse):** raz w tygodniu w jednej sesji mierzymy **`exp000` vs obecny baseline vs PHP-FPM vs FrankenPHP** — skumulowany postęp cytujemy **wyłącznie** z tej kotwicy, nigdy jako iloczyn wcześniejszych `KEEP`ów.

---

## 5. Twarde Guardrails Poprawności i Architektury (niezmienne)
- Zero nowych diffów vs wyrocznia PHP 8.5.13 (`0/207` Laravel, `0/5` WP + testy mutacyjne `ExpNNN*Test`).
- `Truffle loads == 0`, `serverErrors == 0`, `workerRestarts == 0`, `liveDestructibles == 0`, `gcRoots == 0`, `openPdoConnections == 0`.
- `mvn test -pl php-core,php-b1` 100% pass, `B1LintTest` 0 naruszeń, `EMITTED CP <= 2 000` (`B1-09`), `0` `InvokeDynamicInstruction` (`B1-02`), `0` `Unsafe`/`ThreadLocal`, `PhpIrLowerer.lowerFile()` nietknięte, LF-only, `git diff --check` exit 0.
- Brak regresji `> 10%` na `peak_mib`.
