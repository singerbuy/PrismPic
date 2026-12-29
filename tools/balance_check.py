"""Rough Kotlin brace/paren balance check (handles strings, raw strings, templates, comments)."""
import sys
from pathlib import Path


def scan(text: str):
    depth = 0
    paren = 0
    stack = ["C"]  # C code, T template-code, S string, R raw string
    tmpl_brace = [0]
    i, n = 0, len(text)
    while i < n:
        ctx = stack[-1]
        c = text[i]
        n1 = text[i + 1] if i + 1 < n else ""
        n2 = text[i + 2] if i + 2 < n else ""
        if ctx == "S":
            if c == "\\":
                i += 2
                continue
            if c == "$" and n1 == "{":
                stack.append("T")
                tmpl_brace.append(0)
                i += 2
                continue
            if c == '"':
                stack.pop()
                tmpl_brace.pop()
                i += 1
                continue
            i += 1
            continue
        if ctx == "R":
            if c == '"' and n1 == '"' and n2 == '"':
                stack.pop()
                tmpl_brace.pop()
                i += 3
                continue
            i += 1
            continue
        # code / template code
        if c == "/" and n1 == "/":
            j = text.find("\n", i)
            i = n if j < 0 else j
            continue
        if c == "/" and n1 == "*":
            j = text.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        if c == '"':
            if n1 == '"' and n2 == '"':
                stack.append("R")
            else:
                stack.append("S")
            tmpl_brace.append(0)
            i += 1
            continue
        if c == "'":
            j = i + 1
            while j < n and text[j] != "'":
                j += 2 if text[j] == "\\" else 1
            i = j + 1
            continue
        if c == "{":
            depth += 1
            if ctx == "T":
                tmpl_brace[-1] += 1
            i += 1
            continue
        if c == "}":
            if ctx == "T":
                if tmpl_brace[-1] == 0:
                    stack.pop()
                    tmpl_brace.pop()
                    i += 1
                    continue
                tmpl_brace[-1] -= 1
            depth -= 1
            i += 1
            continue
        if c == "(":
            paren += 1
        elif c == ")":
            paren -= 1
        i += 1
    return depth, paren


def main(root):
    bad = 0
    for path in sorted(Path(root).rglob("*.kt")):
        text = path.read_text(encoding="utf-8")
        d, p = scan(text)
        if d != 0 or p != 0:
            print(f"{path.name}: braces={d} parens={p}")
            bad += 1
    print(f"checked; issues={bad}")


if __name__ == "__main__":
    main(sys.argv[1])
