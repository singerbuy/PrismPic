"""Static resource + ViewBinding reference checker for this project."""
import re
import sys
from pathlib import Path

RES = Path("JMComicAndroid/app/src/main/res")
JAVA = Path("JMComicAndroid/app/src/main/java")


def camel(name: str) -> str:
    parts = name.split("_")
    return parts[0] + "".join(p[:1].upper() + p[1:] for p in parts[1:])


def snake(name: str) -> str:
    return re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()


def collect_resources():
    resources = {k: set() for k in ("string", "color", "dimen", "integer", "style", "drawable", "mipmap", "xml", "menu", "layout", "bool", "attr", "array", "raw", "anim", "font")}
    for path in RES.rglob("*.xml"):
        folder = path.parent.name.split("-")[0]
        if folder in ("layout", "menu", "xml", "drawable", "mipmap", "anim", "raw", "font"):
            resources.setdefault(folder, set()).add(path.stem)
        text = path.read_text(encoding="utf-8")
        for tag in ("string", "color", "dimen", "integer", "style", "bool", "attr", "array"):
            for m in re.finditer(rf'<{tag}[^>]*name="([^"]+)"', text):
                resources[tag].add(m.group(1))
    return resources


def main():
    resources = collect_resources()
    problems = []

    # XML @type/name references
    for path in RES.rglob("*.xml"):
        text = path.read_text(encoding="utf-8")
        for m in re.finditer(r'@(string|color|dimen|integer|style|drawable|mipmap|xml|menu|bool|array|anim|font)/([A-Za-z0-9_.]+)', text):
            kind, name = m.group(1), m.group(2)
            if name.startswith("android:"):
                continue
            pool = resources.get(kind, set())
            if name not in pool:
                problems.append(f"{path.name}: missing @{kind}/{name}")
        for m in re.finditer(r'@style/([A-Za-z0-9_.]+)', text):
            if m.group(1) not in resources["style"]:
                problems.append(f"{path.name}: missing @style/{m.group(1)}")

    # Kotlin R.* references
    for path in JAVA.rglob("*.kt"):
        text = path.read_text(encoding="utf-8")
        for m in re.finditer(r'R\.(string|color|dimen|integer|style|drawable|mipmap|xml|menu|bool|array|layout)\.([A-Za-z0-9_]+)', text):
            kind, name = m.group(1), m.group(2)
            if name not in resources.get(kind, set()):
                problems.append(f"{path.name}: missing R.{kind}.{name}")

    # ViewBinding field checks
    layouts = {}
    for path in (RES / "layout").glob("*.xml"):
        ids = re.findall(r'android:id="@\+id/([A-Za-z0-9_]+)"', path.read_text(encoding="utf-8"))
        layouts[path.stem] = {camel(i) for i in ids}
    for path in JAVA.rglob("*.kt"):
        text = path.read_text(encoding="utf-8")
        bindings = set(re.findall(r'import com\.jmcomic\.android\.databinding\.([A-Za-z0-9]+)Binding', text))
        if not bindings:
            continue
        # variable -> binding class, e.g. `private var _binding: FragmentHomeBinding?`
        # or `val dialogBinding = DialogJmLoginBinding.inflate(...)`
        var_to_binding = {}
        for m in re.finditer(r'(?:val|var)\s+(\w+)\s*:\s*([A-Za-z0-9]+)Binding', text):
            var_to_binding[m.group(1)] = m.group(2)
        for m in re.finditer(r'(?:val|var)\s+(\w+)\s*=\s*([A-Z][A-Za-z0-9]*)Binding\.', text):
            var_to_binding[m.group(1)] = m.group(2)
        for var, binding_cls in var_to_binding.items():
            layout = snake(binding_cls.removesuffix("Binding"))
            if layout not in layouts:
                problems.append(f"{path.name}: no layout for {binding_cls}Binding")
                continue
            for m in re.finditer(rf'\b{re.escape(var)}\.([A-Za-z0-9_]+)', text):
                field = m.group(1)
                if field in layouts[layout] or field in ("root", "getRoot"):
                    continue
                problems.append(f"{path.name}: {var}.{field} not in {layout}.xml")

    seen = set()
    for p in problems:
        if p not in seen:
            seen.add(p)
            print(p)
    print(f"problems={len(seen)}")


if __name__ == "__main__":
    sys.exit(main())
