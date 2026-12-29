import pathlib
import re

root = pathlib.Path("JMComicAndroid/app/src/main/java")
files = list(root.rglob("*.kt"))
# class/object/enum name -> set of member-ish names declared in the same file
decls = {}
for path in files:
    text = path.read_text(encoding="utf-8")
    names = re.findall(r"^(?:public |internal |private |open |abstract |sealed |data |enum |annotation )*(?:class|object|interface)\s+([A-Za-z_]\w*)", text, re.M)
    members = set(re.findall(r"^\s{2,}(?:public |internal |private |protected )?(?:suspend )?fun\s+([A-Za-z_]\w*)", text, re.M))
    members |= set(re.findall(r"^\s{2,}(?:public |internal |private |protected )?(?:val|var)\s+([A-Za-z_]\w*)", text, re.M))
    members |= set(re.findall(r"^\s{4,}([A-Z_][A-Z0-9_]*)\s*[,;]", text, re.M))  # enum constants
    for name in names:
        decls.setdefault(name, set()).update(members)

protected = {"name", "entries", "values", "valueOf", "Companion", "equals", "hashCode", "toString"}
problems = set()
for path in files:
    text = path.read_text(encoding="utf-8")
    for m in re.finditer(r"\b([A-Z][A-Za-z0-9_]*)\.([a-zA-Z_][A-Za-z0-9_]*)", text):
        cls, member = m.group(1), m.group(2)
        if cls not in decls or cls in {"R", "BuildConfig"}:
            continue
        if member in decls[cls] or member in protected:
            continue
        problems.add(f"{path.name}: {cls}.{member}")

for p in sorted(problems):
    print(p)
print("candidates:", len(problems))
