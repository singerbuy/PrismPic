import collections
import pathlib
import re

root = pathlib.Path("JMComicAndroid/app/src/main/java")
for path in root.rglob("*.kt"):
    for i, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if '"$"' in line or 'ifBlank { "$" }' in line or 'firstOrNull() ?: "$"' in line:
            print(f"{path.name}:{i}: {line.strip()}")

strings = pathlib.Path("JMComicAndroid/app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
names = re.findall(r'<string name="([^"]+)"', strings)
dups = [k for k, v in collections.Counter(names).items() if v > 1]
print("duplicate strings:", dups)

# Check R.string usages exist
defined = set(names)
missing = set()
for path in root.rglob("*.kt"):
    text = path.read_text(encoding="utf-8")
    for m in re.finditer(r"R\.string\.([A-Za-z0-9_]+)", text):
        if m.group(1) not in defined:
            missing.add(f"{path.name}: R.string.{m.group(1)}")
print("missing strings:", sorted(missing))
