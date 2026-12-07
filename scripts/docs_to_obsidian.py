#!/usr/bin/env python3
"""Converts docs/designs/ into the design notes of the Obsidian vault: the inverse of obsidian_to_docs.py.

    scripts/docs_to_obsidian.py "<vault>/Pyrocube Network/designs" [docs/designs] [--force]
    scripts/docs_to_obsidian.py --check

scripts/designs_status.py says whether this or obsidian_to_docs.py is the one to run. This one refuses
to overwrite notes edited since the last sync, unless given --force.

Every <folder>/README.md becomes the note named by the index's link to it (README.md becomes
Designs). The **Status:** line becomes the [!info] callout, relative links become wikilinks, other
links into the repository become GitHub links, and the names of the games in the index's Games table
become links to their notes. Front matter: status, layer, tags, depends-on and used-by are rebuilt
from the status line and the index; aliases, games, created and any other property are kept from the
existing note, or defaulted for a new one.

--check converts docs/designs to notes and back in a temporary folder, and fails if it does not come
back unchanged.
"""
import re
import shutil
import sys
import tempfile
from pathlib import Path

from designs_status import guard, save
from obsidian_to_docs import (DOCS, GITHUB, INDEX, INDEX_TEXT, PHRASES, convert as to_docs, headings,
                              norm, outside_fences, slug, swap, wrap)

WIKILINK = r"\[\[[^\]]*\]\]"


def front_matter(text):
    """The properties of a note: a list for `key:` followed by `- items`, a string otherwise."""
    m = re.match(r"---\n(.*?)\n---\n", text, re.S)
    data, key = {}, None
    for line in m.group(1).splitlines() if m else []:
        if (item := re.match(r"\s+- (.*)", line)) and key:
            data[key].append(item.group(1).strip('"'))
        elif kv := re.match(r"([\w-]+):\s*(.*)", line):
            key, value = kv.groups()
            data[key] = [] if value in ("", "[]") else value.strip('"')
    return data, (m.group(0) if m else "")


def yaml(data):
    lines = []
    for key, value in data.items():
        if isinstance(value, list):
            lines.append(f"{key}: []" if not value else f"{key}:\n" + "\n".join(f'  - "{v}"' for v in value))
        else:
            lines.append(f"{key}: {value}")
    return "---\n" + "\n".join(lines) + "\n---\n"


def convert(docs, vault):
    index = (docs / "README.md").read_text(encoding="utf-8")
    names = {folder: name for name, folder in re.findall(r"^\| \[([^\]]+)\]\(([\w-]+)/README\.md\)", index, re.M)}
    games_table = re.search(r"^## Games\n(.*?)(?=^## )", index, re.M | re.S)
    games = re.findall(r"^\| ([^|\[\]`]+?) \| `", games_table.group(1), re.M) if games_table else []
    layers = {name: slug(section.split(" and ")[0])
              for section, body in re.findall(r"^### ([^\n]+)\n(.*?)(?=^##|\Z)", index, re.M | re.S)
              for name in re.findall(r"^\| \[([^\]]+)\]\(", body, re.M)}

    files = {(docs / "README.md").resolve(): INDEX}
    for p in sorted(docs.glob("*/README.md")):
        title = re.search(r"^# (.+)$", p.read_text(encoding="utf-8"), re.M).group(1)
        files[p.resolve()] = names.get(p.parent.name) or title.split(":")[0]
    texts = {p: p.read_text(encoding="utf-8") for p in files}
    heads = {p: {slug(h): norm(h) for h in headings(text)} for p, text in texts.items()}
    root = docs.resolve().parent.parent
    vault.mkdir(parents=True, exist_ok=True)

    for path, name in files.items():
        def link(m, sep):
            shown, url = m.group(1), m.group(2)
            if re.match(r"[a-z]+:", url):  # http, mailto
                return m.group(0)
            file, _, anchor = url.partition("#")
            target = (path.parent / file).resolve() if file else path
            if target not in files:
                try:
                    rel = target.relative_to(root).as_posix()
                except ValueError:
                    return m.group(0)
                kind = "tree" if target.is_dir() else "blob"
                return f"[{shown}]({GITHUB}{kind}/main/{rel}{'#' + anchor if anchor else ''})"
            note = files[target]
            if not anchor:
                return f"[[{note}{'' if shown == note else sep + shown}]]"
            heading = heads[target].get(anchor)
            if heading is None:
                print(f"warning: {name}: no heading #{anchor} in {note}", file=sys.stderr)
                heading = anchor
            return f"[[{note}#{heading}{sep}{shown}]]"  # always aliased: Obsidian shows "Note > Heading" otherwise

        def game_links(s):
            if not games:
                return s
            pattern = r"\b(" + "|".join(map(re.escape, games)) + r")\b"
            parts = re.split(rf"({WIKILINK}|`[^`\n]*`)", s)
            return "".join(p if i % 2 else re.sub(pattern, r"[[\1]]", p) for i, p in enumerate(parts))

        def part(s):
            s = "\n".join(game_links(re.sub(r"\[([^\]]*)\]\(([^)\s]+)\)",
                                            lambda m: link(m, "\\|" if line.lstrip().startswith("|") else "|"),
                                            line))
                          for line in s.split("\n"))
            return re.sub(r"\A(# [^\n]+\n\n)\*\*Status:\*\* ((?:.+\n)+)", callout, s, count=1)

        def callout(m):  # only the status line under the title
            status, _, rest = " ".join(m.group(2).split()).partition(". ")
            head = m.group(1) + "> [!info] Status: " + status.rstrip(".") + "\n"
            return head + (wrap(rest, WIKILINK, "> ") + "\n" if rest else "")

        text = texts[path]
        if name == INDEX:
            text = swap(text, INDEX_TEXT, 1, warn=True)
        body = outside_fences(swap(text, PHRASES, 1), part)

        dest = vault / f"{name}.md"
        old, old_raw = front_matter(dest.read_text(encoding="utf-8")) if dest.exists() else ({}, "")
        if name == INDEX:
            dest.write_text((old_raw or "---\ntags:\n  - pyrocube/design\n---\n") + body, encoding="utf-8")
            continue
        co = re.search(r"^> \[!info\] Status: (.*)\n((?:>.*\n)*)", body, re.M)
        status, said = (co.group(1), co.group(2)) if co else ("Draft", "")

        def linked(label):
            seg = said.split(f"**{label}:**")[1] if f"**{label}:**" in said else ""
            seg = re.split(r"\*\*(?:Depends on|Used by|Code):\*\*", seg)[0]
            notes = {n.split("#")[0] for n in re.findall(r"\[\[([^\]|\\]+)", seg)}
            return sorted(n for n in notes if n in files.values() and n != INDEX)

        layer = layers.get(name) or old.get("layer", "")
        title = re.search(r"^# (.+)$", body, re.M).group(1)
        data = {
            "aliases": old.get("aliases", [title] if title != name else []),
            "tags": ["pyrocube/design", f"pyrocube/design/{layer}"]
                    + [t for t in old.get("tags", []) if not t.startswith("pyrocube/design")],
            "status": status.split(",")[0].split()[0].lower(),
            "created": old.get("created") or (re.findall(r"\d{4}-\d\d-\d\d", status) or [""])[0],
            "layer": layer,
            "games": old.get("games", [f"[[{g}]]" for g in games]),
            "depends-on": [f"[[{n}]]" for n in linked("Depends on")],
            "used-by": [f"[[{n}]]" for n in linked("Used by")],
        }
        data |= {k: v for k, v in old.items() if k not in data}
        dest.write_text(yaml(data) + body, encoding="utf-8")

    for p in sorted(vault.glob("*.md")):
        if p.stem not in files.values():
            print(f"not in docs/designs, left as is: {p.name}", file=sys.stderr)


def check():
    """docs/designs -> notes -> docs/designs must give back the same files."""
    with tempfile.TemporaryDirectory() as tmp:
        vault, docs = Path(tmp) / "vault", Path(tmp) / "docs" / "designs"
        convert(DOCS, vault)
        docs.mkdir(parents=True)
        shutil.copy(DOCS / "README.md", docs / "README.md")  # the folder names
        to_docs(vault, docs)
        changed = [p.relative_to(DOCS) for p in sorted(DOCS.rglob("*.md"))
                   if not (docs / p.relative_to(DOCS)).exists()
                   or (docs / p.relative_to(DOCS)).read_text(encoding="utf-8") != p.read_text(encoding="utf-8")]
    if changed:
        sys.exit("round trip changes: " + ", ".join(map(str, changed)))
    print("round trip ok")


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if a != "--force"]
    if args == ["--check"]:
        check()
    elif 1 <= len(args) <= 2:
        vault, docs = Path(args[0]), Path(args[1]) if len(args) == 2 else DOCS
        guard(vault, docs, "vault", "--force" in sys.argv)
        convert(docs, vault)
        save(vault, docs, "docs -> vault")
    else:
        sys.exit(__doc__)
