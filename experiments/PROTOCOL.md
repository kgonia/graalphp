# W5-11 Autoresearch Protocol (Frozen Ground Truth)

**Cel kampanii (Najszybszy runtime PHP na świecie):**
1. **Kamień milowy 1:** Pobić **PHP-FPM 8.5 + Tracing JIT + nginx** (`594.5 req/s` na `balanced` / `~620 req/s` na `performance`) na Laravel 13 P1 `mix3` (4w / 16 VU, 4 rdzenie CPU).
2. **Kamień milowy 2:** Pobić **FrankenPHP (Go/Caddy + PHP 8.5 Octane + Tracing JIT)** (`~790–827 req/s` na `performance`) → cel **`> 850 req/s`** na tym samym, niezmodyfikowanym kodzie Laravela 13 (`0/207` diffów, `0` Truffle loads).

## 1. Zamrożony benchmark (Ground Truth)
- **Maszyna:** `work-laptop` (CPUs 0–3 server, 4–7 MariaDB 11.4, 8–11 k6).
- **Harness:** `~/b1-bench/w5-10-jdk28/lib-w511.sh` + `bench.js` + `expected/` (207 URLs vs php-fpm oracle).
- **Flagi JVM (`J28-A`, stałe):**
  `--enable-preview -Xms512m -Xmx512m -XX:+AlwaysPreTouch -XX:MetaspaceSize=192m -XX:+UseCompactObjectHeaders -XX:+UseParallelGC -XX:NewRatio=1 -XX:ReservedCodeCacheSize=256m -XX:FreqInlineSize=500 -XX:MaxInlineLevel=15 -XX:+UseTransparentHugePages -Dsun.net.httpserver.nodelay=true`
- **Protokół pomiaru:** 2 rundy w **symetrycznej kolejności ABBA (`B1 → 45s → A1 → 45s → A2 → 45s → B2`)** (60 s warmup → 207-URL diff → 1-VU lat × 200 → 15 s `mix1` / `mix2` / `mix3` @ 16 VU). Symetria ABBA (średnia pozycja B = 2.5, A = 2.5) znosi liniowy dryf termiczny, który w kolejności BABA karał `A2` na 4. slocie.
- **Profil zasilania (od `exp004-abba` / `exp005`):** `balanced` (ustawione ręcznie przez właściciela na `work-laptop` na czas kampanii A/B) + 30–45 s cool-down między rundami. Finałowe porównanie B1 vs PHP-FPM back-to-back na `performance`.

## 2. Metryka główna i bramka `keep` / `discard`
- **Metryka główna:** `mix3_rps` (średnia z A1 i A2 vs średnia z B1 i B2).
- **Warunek `keep`:**
  1. `mix3_rps` > baseline o co najmniej **+1.5%** i wygrana w **obu** rundach (`A1 > B1` oraz `A2 > B2`), LUB wyraźna redukcja alokacji/kodu bez spadku throughput.
  2. Wszystkie **guardrails** zielone:
     - `diffs/207 == 0`, `Truffle loads == 0`, `serverErrors == 0`, `workerRestarts == 0`, `liveDestructibles == 0`, `gcRoots == 0`, `openPdoConnections == 0`.
     - Lokalne testy `php-core` + `php-b1` 100% pass, `B1BenchMain check` OK, `B1LINT violations == 0`, `git diff --check` EXIT 0.
     - Brak regresji `> 3%` na `mix1`/`mix2`/`/chirps` 1-VU p50 ani `> 10%` na `peak_mib`.
     - Twarde inwarianty B1 (`B1-02`, `B1-09`, `B1-13`, `B1-14`, 0 Truffle/Unsafe/ThreadLocal/`var`).
- **Warunek `discard`:** Wynik gorszy, remis w granicach szumu (`< +1.5%` przy nietrywialnej złożoności) lub złamany guardrail → `git revert` / cofnięcie zmiany, **wpis w `results.tsv` i `LOG.md` zostaje na zawsze**.

## 3. Jedna hipoteza = jeden eksperyment
Każdy `expNNN` testuje **dokładnie jedną** logiczną zmianę z jawnie zapisaną hipotezą i warunkiem falsyfikacji przed uruchomieniem benchmarku.
