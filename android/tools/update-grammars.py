#!/usr/bin/env python3
"""Refresh the TextMate grammars the app colours code blocks with (app/src/main/assets/grammars).

Run from anywhere: python3 android/tools/update-grammars.py [--offline]

Downloads each grammar from its upstream repository (through the GitHub API, which is faster than
raw.githubusercontent.com), then minifies it and drops capture entries that are not objects (stray "comment"
strings in VS Code's YAML grammars, for example): vscode-textmate ignores those, but kotlin-textmate's JSON reader
rejects the whole grammar. --offline only cleans the files already there.

After a refresh: run the app's unit tests (CodeHighlightTest checks every file's scope against GRAMMAR_FILES in
ui/CodeHighlight.kt), and keep android/licenses/textmate-grammars.md in step when a source changes.
"""
import json
import pathlib
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor

ASSETS = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/grammars"
VSCODE = ("microsoft/vscode", "main", "extensions/{}.tmLanguage.json")

# (repo, ref, path in repo, file name in assets)
SOURCES = [
    (*VSCODE[:2], VSCODE[2].format(p), name or p.rsplit("/", 1)[1])
    for p, name in [
        ("bat/syntaxes/batchfile", None), ("cpp/syntaxes/c", None), ("cpp/syntaxes/cpp", None),
        ("cpp/syntaxes/cpp.embedded.macro", None), ("csharp/syntaxes/csharp", None), ("css/syntaxes/css", None),
        ("dart/syntaxes/dart", None), ("diff/syntaxes/diff", None), ("docker/syntaxes/docker", None),
        ("dotenv/syntaxes/dotenv", None), ("go/syntaxes/go", None), ("groovy/syntaxes/groovy", None),
        ("html/syntaxes/html", None), ("ini/syntaxes/ini", None), ("java/syntaxes/java", None),
        ("javascript/syntaxes/JavaScript", None), ("javascript/syntaxes/JavaScriptReact", None),
        ("json/syntaxes/JSON", None), ("json/syntaxes/JSONC", None), ("json/syntaxes/JSONL", None),
        ("log/syntaxes/log", None), ("lua/syntaxes/lua", None), ("make/syntaxes/make", None),
        ("markdown-basics/syntaxes/markdown", None), ("perl/syntaxes/perl", None), ("php/syntaxes/php", None),
        ("php/syntaxes/html", "php-html"), ("powershell/syntaxes/powershell", None),
        ("python/syntaxes/MagicPython", None), ("python/syntaxes/MagicRegExp", None), ("r/syntaxes/r", None),
        ("ruby/syntaxes/ruby", None), ("rust/syntaxes/rust", None), ("scss/syntaxes/scss", None),
        ("scss/syntaxes/sassdoc", None), ("shellscript/syntaxes/shell-unix-bash", None), ("sql/syntaxes/sql", None),
        ("swift/syntaxes/swift", None), ("typescript-basics/syntaxes/TypeScript", None),
        ("typescript-basics/syntaxes/TypeScriptReact", None), ("xml/syntaxes/xml", None),
        ("yaml/syntaxes/yaml", None), ("yaml/syntaxes/yaml-1.0", None), ("yaml/syntaxes/yaml-1.1", None),
        ("yaml/syntaxes/yaml-1.2", None), ("yaml/syntaxes/yaml-1.3", None), ("yaml/syntaxes/yaml-embedded", None),
    ]
] + [
    ("nishtahir/language-kotlin", "master", "dist/Kotlin.JSON-tmLanguage", "kotlin"),
    ("tamasfe/taplo", "master", "editors/vscode/toml.tmLanguage.json", "toml"),
]

CAPTURES = {"captures", "beginCaptures", "endCaptures", "whileCaptures"}


def clean(node):
    if isinstance(node, dict):
        out = {}
        for key, value in node.items():
            if key in CAPTURES and isinstance(value, dict):
                value = {k: v for k, v in value.items() if isinstance(v, dict)}
            out[key] = clean(value)
        return out
    if isinstance(node, list):
        return [clean(v) for v in node]
    return node


def fetch(source):
    repo, ref, path, name = source
    req = urllib.request.Request(
        f"https://api.github.com/repos/{repo}/contents/{path}?ref={ref}",
        headers={"Accept": "application/vnd.github.raw", "User-Agent": "krewd-grammar-update"},
    )
    with urllib.request.urlopen(req, timeout=90) as response:
        (ASSETS / f"{name}.tmLanguage.json").write_bytes(response.read())
    return name


def main():
    ASSETS.mkdir(parents=True, exist_ok=True)
    if "--offline" not in sys.argv:
        with ThreadPoolExecutor(8) as pool:
            for name in pool.map(fetch, SOURCES):
                print("fetched", name)
    for file in sorted(ASSETS.glob("*.tmLanguage.json")):
        data = clean(json.loads(file.read_text(encoding="utf-8")))
        file.write_text(json.dumps(data, separators=(",", ":"), ensure_ascii=False), encoding="utf-8")
        print("cleaned", file.name, data.get("scopeName"))


if __name__ == "__main__":
    main()
