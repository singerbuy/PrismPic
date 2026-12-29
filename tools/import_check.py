import pathlib
import re

root = pathlib.Path("JMComicAndroid/app/src/main/java")
files = list(root.rglob("*.kt"))
decls = {}
for path in files:
    text = path.read_text(encoding="utf-8")
    pkg_match = re.search(r"^package\s+([\w.]+)", text, re.M)
    if not pkg_match:
        continue
    pkg = pkg_match.group(1)
    names = set()
    names |= set(re.findall(r"\b(?:class|interface|object|typealias)\s+([A-Za-z_]\w*)", text))
    names |= set(re.findall(r"\bfun\s+(?:<[^>]+>\s*)?(?:[A-Za-z_][\w.<>?]*\.)?([A-Za-z_]\w*)\s*\(", text))
    names |= set(re.findall(r"\b(?:const\s+)?(?:val|var)\s+([A-Za-z_]\w*)", text))
    decls.setdefault(pkg, set()).update(names)

problems = []
for path in files:
    text = path.read_text(encoding="utf-8")
    for m in re.finditer(r"^import\s+(com\.jmcomic\.android(?:\.[\w]+)+)(?:\.\*)?$", text, re.M):
        fq = m.group(1)
        parts = fq.split(".")
        if parts[-2:] == ["android", "R"] or fq.endswith(".R") or fq.endswith("BuildConfig"):
            continue
        if ".databinding." in fq:
            continue
        # Find the longest prefix that is a package; remainder is the symbol.
        found = False
        for cut in range(len(parts), 0, -1):
            pkg = ".".join(parts[:cut])
            sym = ".".join(parts[cut:])
            if pkg in decls and (not sym or sym.split(".")[0] in decls[pkg]):
                found = True
                break
        if not found:
            problems.append(f"{path.name}: unresolved import {fq}")

for p in sorted(set(problems)):
    print(p)
print("unresolved imports:", len(set(problems)))
