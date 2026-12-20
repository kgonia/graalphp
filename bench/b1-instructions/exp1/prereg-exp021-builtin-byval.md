# Eksperyment 1 (Diagnostyka wykonana) + Preregistracja G1–G8 (`exp021` — Statyczne `byRef` przez `B1BuiltinRegistry`)

20 grudnia 2026 · Bazuje na surowych danych `alias-native.tgz`, `alias-jit.tgz`, `alias-measurements.tgz` (`main` @ `920d4a4d`, JAR `b1-exp016-mr.jar`) oraz korpusie `target/gate2/wordpress/wp-includes`.

> **Uwaga o linii bazowej:** Poniższe pomiary pochodzą z `b1-exp016-mr.jar` (`main`). Na gałęzi `exp/w5-11-bank` (`exp020`) zoptymalizowano już część symboli widocznych w `lar-pmu2` (`staticPropertyOf`, `B1Types.accept/matches`, `B1Frame.checkFast`). Kolejne testy A/B należy uruchamiać na aktualnym `HEAD` wybranej gałęzi i podać jej `sha256` w manifeście (H5).

---

## 1. Wyniki Eksperymentu 1 (wykonane na surowych danych i pełnym korpusie)

### 1.1 Rozbicie worka `other` (`46,34%` WP / `62,99%` Laravel)
Odtwarzalne skryptem `profile_breakdown.py` na `wp-pmu2` i `lar-pmu2`:

| Kategoria szczegółowa | WordPress (`wp-pmu2`) | Laravel (`lar-pmu2`) |
|---|---:|---:|
| `generated_php` (`run`, `runLeaf`, `invoke*`, `coldBranch*`, `fragmentBlock*`) | 22,88% | 20,26% |
| `arrays` (`B1Array*`) + `dim` (`B1RequestContext.dim*`) | 15,43% + 2,19% = **17,62%** | 5,07% + 1,64% = **6,71%** |
| `ownership_4` + `frame_other` + `frame_lifecycle_other` | 7,30% + 5,38% + 1,24% = **13,92%** | 6,07% + 2,45% + 1,02% = **9,54%** |
| `objects_props` (`B1PropSite`, `B1Object`, `B1ClassRuntime`, `B1InternalObject`) | 7,90% | 9,03% (7,49% bez `B1InternalObject`) |
| `req_ctx_other` (`test`, `concat`, `staticPropertyOf`, `compareSlow`, ...) | 6,85% | 14,00% |
| `strings_regex` (`B1Bytes`, `B1StringBuiltins`, `PcreCore`, `B1MbBuiltins`) | 5,89% | 9,22% |
| `dispatch_builtins` (`B1Builtin.framed`, ...) | 3,39% | 4,81% |
| `jvm_stubs_vm` (`jbyte_disjoint_arraycopy_stub`, ...) | 3,48% | 5,06% |
| `unmapped` | 5,20% | 2,99% |

- **#1 pojedynczy symbol w `other` w OBU aplikacjach:** `B1Builtin.framed` (**1,62%** WP, **2,53%** Laravel).
- **Korekta założenia o `Mode.FRAME`:** W `wp-pmu2` chunkowane `fragmentBlock*` to tylko **0,55%** instrukcji (`coldBranch*` = 0,68%), a `B1Frame.read(int)` (`readFrame`) to **0,13%** WP i **0,005%** Laravela. W telemetrii `Dim` 91,9% wykonań WP (`194 396 / 211 506`) działa w `JVM_LOCAL`/`LEAF`, a tylko 3,6% w `FRAME`/`frameFast`.

### 1.2 Audyt C2 `DesiredMethodLimit` i struktury bajtkodu (`alias-jit.tgz`)
- **`WP_Hook::apply_filters` (`Compiled7`, `1 868 B`, `127` wywołań):**
  - **63 / 127 wywołań (49,6%)** to operacje własności i `kept`: `releaseOwned=19`, `drainKept=13`, `retain=9`, `unwindKept=9`, `keptMark=7`, `unwindOwned=6` + `28` zapisów `frame.line` i `24` wpisy w tabeli wyjątków.
  - `hasByRef` występuje tylko **1 raz** (`call_user_func`).
  - C2 (`11168`) odrzucił od `bci 1042` nie tylko `12/12` par `read`+`dimBytes`, ale też **`12/12` wywołań `B1Frame.releaseOwned`** z powodu `size > DesiredMethodLimit`.
- **`utf8_uri_encode` (`Compiled16`, `3 171 B`, `178` wywołań):**
  - `boxLong=28`, `unwindOwned=14`, `releaseOwned=12`, `read=11`, `hasByRef=4`, `line_stores=43`. C2 (`12609`) włączył wszystkie `read`/`releaseOwned`, ale odrzucił `7/7` `unwindOwned` (`size > DesiredMethodLimit`).
- **Laravel `isEnumCastable` (`Compiled89`, `1 427 B`, `100` wywołań):**
  - `releaseOwned=19`, `hasByRef=6`, `byRef=6`, `reference=6`, `temp=6`, `box=5`, **`namespacedFunction=4`**.
  - **Wyjaśnienie zera w Laravelu dla `builtinAll`:** kod Laravela działa w przestrzeniach nazw (`Illuminate\...`), więc niekwalifikowane wywołania builtinów trafiają do `namespacedFunction` i są odrzucane przez warunek `!name.contains("\\")`.

### 1.3 Pełny korpus `wp-includes` (1 179 plików, 10 256 funkcji) — `FullBuiltinProbe.java`
- Nie-intrinsykowe argumenty `bindVariable`: **48 348** (poza `3 940` już wyjętymi przez `INTRINSICS`).
- **`global_builtin_byVal`:** **13 134 (27,2%)** w **2 937 / 10 256** kwalifikujących się funkcjach (**28,6%**).
- `global_builtin_byRef`: 516 (1,1%), `namespaced_builtin_cand`: 0, `other_function_calls`: 15 494 (32,0%), `method_static_calls`: 19 149 (39,6%), `dynamic_calls`: 55 (0,1%).
- `B1BuiltinRegistry.builtin("call_user_func")` jest obecne z `byRef(0)=false`, `byRef(1)=false`.

---

## 2. Preregistracja `exp021` (G1–G8) — Statyczne `byRef` przez `B1BuiltinRegistry`

| Punkt | Specyfikacja |
|---|---|
| **G1 (Dowód HEAD)** | `FullBuiltinProbe` potwierdza `13 134` argumentów `bindVariable` (27,2%) w `2 937` funkcjach WP przechodzących przez `sendAndStoreVariable` z gałęzią `hasByRef`/`byRef` mimo stałej sygnatury `byRef(i)==false` w `B1BuiltinRegistry`. `B1Analysis.Uses.argument` (L1476) sprawdza tylko 20 `INTRINSICS`. |
| **G2 (Frekwencja dynamiczna)** | Na WP `GET /`: `14 212` przekazań/żądanie w samej grupie zmiennych z `Dim` (`send.allBuiltin.1` w `summary.json`); pełna frekwencja wszystkich argumentów do zmierzenia w przebiegu diagnostycznym na `work-laptop` przed wdrożeniem (Krok 0 poniżej). Na Laravel `/chirps`: dla zmiennych z `Dim` = `0` z powodu przestrzeni nazw (`namespacedFunction`). |
| **G3 (Hit-rate i koszt miss)** | 100% statyczne trafienie dla niekwalifikowanych globalnych builtinów (PHP zabrania redefinicji globalnych funkcji wbudowanych; wykluczamy `name.contains("\\")`, `unpack`, `name != null`, `receiver != null`, `dynamicName != null`). Koszt ścieżki miss = brak (pozostałe wywołania bez zmian). |
| **G4 (Budżet `ΔM`)** | Warunek wejścia do implementacji: wyznaczone `SE_M` dla WP z kalibracji A/A (Eksperyment 0) oraz szacowane `ΔM >= max(0,5%, 3 × SE_M)` wynikające z sumy: (a) usunięcia `hasByRef`/`byRef` + `store`/`drop`, (b) odblokowania `scalarCvs`/`longCvs`/`returnMoves`, (c) ewentualnego odblokowania inliningu w `WP_Hook::apply_filters` i pokrewnych metodach. |
| **G5 (Atrybucja w jednostce bramki)** | Spadek próbek w `generated_php` (`run`), `readLocal` (`0,52%` WP) i pośrednio `ownership_4` (`7,30%` WP, gdy `releaseOwned` przestanie wpadać w `DesiredMethodLimit` lub ubędzie `store`/`drop`). |
| **G6 (Falsyfikator)** | W porównaniu `ABBA` + `BAAB` (4/ramię): brak spadku `M >= θ_M` na WP **oraz** brak redukcji odrzuceń `DesiredMethodLimit` w `WP_Hook::apply_filters` / Top-15 metodach → **DISCARD** i zamknięcie tematu `boxable`-przez-argument. |
| **G7 (Rozmiar i inlining)** | Zmiana wyłącznie **zmniejsza** rozmiar bajtkodu (usuwa gałąź `byRef` w `sendAndStoreVariable` oraz `B1Frame.read` dla zmiennych opuszczających `boxable`). Weryfikacja `CodeCache`, `L1i MPKI` i `LogCompilation` dla `WP_Hook::apply_filters` i `utf8_uri_encode`. |
| **G8 (Jedna hipoteza)** | Zmiana obejmuje wyłącznie rozpoznanie globalnych builtinów `byRef(i)==false` w `B1Analysis.Uses` i `B1BytecodeEmit.sendAndStoreVariable`. Poprawka `QuietRead` w `arrayCvs` idzie osobnym commitem. |

---

## 3. Runbook do wykonania na `work-laptop` (Linux, PMU)

1. **Eksperyment 0 (Kalibracja A/A na WP i Laravelu, H2 + H10):**
   - Uruchomić `baseline` vs `baseline` (4 uruchomienia/ramię, po 2 okna `fixed-N`) z `perf stat --per-thread` (oddzielnie wątki workerów PHP) na `GET /` (`N=1 200`) i Laravel `mix2`/`mix3`.
   - Zapisać `SE_M`, `SE_C`, `θ_M`, `θ_C` i sprawdzić logi `k6`/serwera pod kątem `Broken pipe` (czy występują tylko w rozgrzewaniu przy `timeout`/zamykaniu połączeń).
2. **Dopełnienie Eksperymentu 1 (kontrola kosztu wyinlinowanego ownershipu):**
   - Jeden przebieg diagnostyczny `perf` z `-XX:CompileCommand=dontinline,pl.codeloom.php.b1.runtime.B1Frame::releaseOwned` (oraz osobno `retain`, `unwindOwned`) na WP i Laravelu — daje górne ograniczenie realnego udziału ownershipu ukrytego dotąd w `generated_php` (`22,9%` / `20,3%`).
3. **Preregistracja i test A/B `exp021` (tylko jeśli G4 >= `θ_M`):**
   - Dodać testy mutacyjne przeciw PHP 8.5.13 dla `call_user_func` z callbackiem by-ref, destruktorów przy `store`/`drop` i przypadków A–F z `opus.md` w trybach `JVM_LOCAL`, `FRAME` i `COLD`.
   - Uruchomić `ABBA` + `BAAB` (4/ramię) i ocenić wg macierzy decyzji z `PROTOCOL.md`.
4. **Kolejny cel (Eksperyment 3 — jeśli `WP_Hook` nadal trafia w `DesiredMethodLimit`):**
   - Redukcja rozmiaru `WP_Hook::apply_filters` celowana w **63 wywołania ownership/`kept`** (zwijanie zimnych ścieżek `unwindOwned`/`unwindKept` w 24 handlerach wyjątków do wspólnego epilogu zamiast rozbijania gorącej pętli).
