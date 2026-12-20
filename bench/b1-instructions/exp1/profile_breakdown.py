"""Fine-grained breakdown of perf ips + code.map and C2 javap/relevant.xml dumps."""
import bisect
import re
import sys
from collections import Counter
from pathlib import Path


def load_code_map(folder: Path):
    pairs = []
    for line in (folder / "code.map").read_text(errors="replace").splitlines():
        p = line.split(None, 2)
        if len(p) < 3:
            continue
        lo = int(p[0], 16)
        pairs.append((lo, lo + int(p[1], 16), p[2]))
    pairs.sort()
    starts = [p[0] for p in pairs]
    return pairs, starts


def short_sym(sym: str) -> str:
    s = sym.strip()
    if s == "?":
        return "?"
    m = re.search(r"([A-Za-z0-9_$.]+(?:/0x[0-9a-f]+)?[.:][A-Za-z0-9_$<>]+)\(", s)
    if m:
        name = m.group(1)
        name = re.sub(r"pl\.codeloom\.php\.b1\.runtime\.", "rt.", name)
        name = re.sub(r"pl\.codeloom\.php\.b1\.", "b1.", name)
        name = re.sub(r"pl\.codeloom\.php\.core\.", "core.", name)
        name = re.sub(r"pl\.codeloom\.php\.", "php.", name)
        name = re.sub(r"java\.lang\.", "j.l.", name)
        name = re.sub(r"java\.util\.", "j.u.", name)
        name = re.sub(r"jdk\.internal\.", "jdk.", name)
        return name
    return s[:80]


def classify_fine(sym: str) -> str:
    if sym == "?":
        return "unmapped"
    owner = sym.split("(", 1)[0].split()[-1]
    if "B1Frame.read(" in sym or "B1Frame.quiet(" in sym or "B1Frame.readDeferred(" in sym:
        return "readLocal" if "java.lang.Object" in sym.split("(", 1)[1] else "readFrame"
    if re.search(r"B1Frame\.(unwindOwned|releaseOwned)\(|B1Object\.(retain|releaseOther)\(", sym):
        return "ownership_4"
    if re.search(r"B1Frame\.(store|drop|drainKept|release|leave|enter|bound|mirror|arg|param|frame)$", owner):
        return "frame_lifecycle_other"
    if ".B1Frame." in owner:
        return "frame_other"
    if owner.startswith("pl.codeloom.php.b1.runtime.B1Array"):
        return "arrays"
    if re.search(r"B1RequestContext\.(issetDim|dim)", owner):
        return "dim"
    if ".B1RequestContext." in owner:
        return "req_ctx_other"
    if owner.startswith("pl.codeloom.php.b1.Compiled"):
        return "generated_php"
    if any(k in owner for k in (".B1PropSite.", ".B1Object.", ".B1Class", ".B1InternalObject.")):
        return "objects_props"
    if any(k in owner for k in (".B1Bytes.", ".B1String", ".StringCore.", ".PcreCore.", ".B1MbBuiltins.", ".Regex")):
        return "strings_regex"
    if any(k in owner for k in (".B1Callable.", ".B1Dispatch", ".B1Builtin", ".B1MethodSite.")):
        return "dispatch_builtins"
    if owner.startswith("pl.codeloom.php."):
        return "php_runtime_other"
    if any(k in owner.lower() for k in ("mariadb", "jdbc", "sql")):
        return "jdbc_mariadb"
    if any(k in owner for k in ("sun.net.httpserver", "java.net.", "sun.nio.")):
        return "http_nio"
    if any(owner.startswith(p) for p in ("java.", "jdk.", "sun.")):
        return "jdk_stdlib"
    if any(k in sym for k in ("StubRoutines", "Interpreter", "vtable", "itable", "Adapter", "Runtime")):
        return "jvm_stubs_vm"
    return "native_or_misc"


def analyze_profile(folder: Path):
    pairs, starts = load_code_map(folder)
    fine = Counter()
    other_syms = Counter()
    gen_kinds = Counter()
    total = 0
    gen_total = 0

    for line in (folder / "ips").read_text().splitlines():
        if not line.strip():
            continue
        period_s, ip_s = line.split()[:2]
        period = int(period_s)
        ip = int(ip_s, 16)
        pos = bisect.bisect_right(starts, ip) - 1
        sym = pairs[pos][2] if pos >= 0 and ip < pairs[pos][1] else "?"
        total += period
        fine[classify_fine(sym)] += period

        if "pl.codeloom.php.b1.Compiled" in sym:
            gen_total += period
            m = re.search(r"Compiled\d+/0x[0-9a-f]+\.([A-Za-z0-9_$<>]+)\(", sym)
            name = m.group(1) if m else "other"
            for prefix in ("coldBranch", "fragmentBlock", "dispatchRegion", "invoke"):
                if name.startswith(prefix):
                    name = prefix + "*"
                    break
            gen_kinds[name] += period

        orig_cat = "other" if sym != "?" else "unmapped"
        if "B1Frame.read(" in sym or "B1Frame.quiet(" in sym or "B1Frame.readDeferred(" in sym:
            orig_cat = "read"
        elif re.search(r"B1Frame\.(unwindOwned|releaseOwned)\(|B1Object\.(retain|releaseOther)\(", sym):
            orig_cat = "ownership"
        elif sym.split("(")[0].split()[-1].startswith("pl.codeloom.php.b1.runtime.B1Array"):
            orig_cat = "arrays"
        elif re.search(r"B1RequestContext\.(issetDim|dim)", sym):
            orig_cat = "dim"
        elif "pl.codeloom.php.b1.Compiled" in sym:
            orig_cat = "generated"
        if orig_cat == "other":
            other_syms[short_sym(sym)] += period

    print(f"=== {folder.name} (total period={total}) ===")
    print("-- Fine-grained categories --")
    for k, v in fine.most_common():
        print(f"  {100.0 * v / total:6.2f}%  {k}")
    print(f"-- Generated PHP split ({100.0 * gen_total / total:.2f}% of total) --")
    for k, v in gen_kinds.most_common():
        print(f"  {100.0 * v / total:6.2f}%  {k}")
    print("-- Top 25 symbols inside report.py 'other' --")
    for k, v in other_syms.most_common(25):
        print(f"  {100.0 * v / total:6.2f}%  {k}")
    print()


if __name__ == "__main__":
    for arg in sys.argv[1:]:
        analyze_profile(Path(arg))
