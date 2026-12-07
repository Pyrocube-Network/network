#!/usr/bin/env python3
"""Converts the design notes of the Obsidian vault into docs/designs/ (GitHub markdown).

    scripts/obsidian_to_docs.py "<vault>/Pyrocube Network/designs" [docs/designs] [--force]

scripts/designs_status.py says whether this or docs_to_obsidian.py is the one to run. This one refuses
to overwrite docs/designs when it was edited since the last sync, unless given --force.

Every note becomes <folder>/README.md (the index note, Designs, becomes README.md). Folder names
come from the links of the index's tables; a note not listed there gets a folder named after it.
Front matter is dropped, the [!info] callout becomes the **Status:** line, wikilinks become relative
links, links to notes that exist only in the vault (the game notes) become plain text, and GitHub
links to the repository become relative paths. The inverse is docs_to_obsidian.py.
"""
import os
import re
import sys
import textwrap
from pathlib import Path

GITHUB = "https://github.com/Pyrocube-Network/network/"
DOCS = Path(__file__).resolve().parent.parent / "docs" / "designs"
INDEX = "Designs"  # the vault note that is docs/designs/README.md

# Text that differs on purpose between the vault and the repository: (vault, repository).
INDEX_TEXT = [
    ("# Designs\n\nBack to [[Pyrocube Network/README|Pyrocube Network]].\n\n", "# Designs\n\n"),
    ("""Design documents for the core systems of the network, written **before** their code. Each system is
one note in this folder, named after the system. Systems are written for **any game** of the network,
present or future: what a game needs that is its own (its content, its settings, the parts of a
system it turns on) is chosen by the game and recorded in its note, never written into a system
(principle 14). Other files (diagrams, canvases, a second note for a large part) go next to it and
are linked from it.""",
     """Design documents for the core systems of the network, written **before** their code. Each system has
one folder, `docs/designs/<system>/`, whose `README.md` is the design. Other files (diagrams, a second
document for a large part) go in the same folder. Systems are written for **any game** of the network,
present or future: what a game needs that is its own (its content, its settings, the parts of a
system it turns on) is chosen by the game and recorded with the game's design, never written into a
system (principle 14)."""),
    ("""is built, the documentation of how to use it goes where the rest of the user documentation is, in the
repository's [`docs/`](https://github.com/Pyrocube-Network/network/tree/main/docs) (`docs/api/`), and
the design stays here as the record of why it is the way it is.""",
     """is built, the documentation of how to use it goes where the rest of the user documentation is
(`docs/api/`), and the design stays here as the record of why it is the way it is."""),
    ("""The systems are shared by every game of the network; each game note says which ones it relies on and
what is specific to it.""",
     """The systems are shared by every game of the network; each game's design says which ones it relies on
and what is specific to it."""),
    ("and game id, and a `project <letter>/Project <Letter>.md` note.", "and game id."),
    ("""1. **Properties and status callout**: the note's properties are `status`, `created`, `layer`, `games`,
   `depends-on` and `used-by` (links, so the graph and backlinks show the dependencies; `tags` are
   `pyrocube/design` and `pyrocube/design/<layer>`). The `[!info]` callout under the title says the
   same in words: what the design depends on, and where its code will live.""",
     "1. **Status line**: status, date, what the design depends on, where its code will live."),
]
PHRASES = [  # in every design, after INDEX_TEXT
    ("its note records those choices", "its design records those choices"),
    ("game's note", "game's design"),
]
FENCE = re.compile(r"(^```.*?^```[^\n]*$)", re.M | re.S)


def norm(heading):
    """A heading as Obsidian writes it in a link: without : # | ^ [ ]."""
    return re.sub(r"\s+", " ", re.sub(r"[:#|^\[\]]", "", heading)).strip()


def slug(heading):
    """The GitHub anchor of a heading."""
    return re.sub(r"[^\w\- ]", "", heading.lower()).replace(" ", "-")


def headings(text):
    return re.findall(r"^#{1,6} (.+)$", FENCE.sub("", text), re.M)


def outside_fences(text, fn):
    parts = FENCE.split(text)
    return "".join(part if i % 2 else fn(part) for i, part in enumerate(parts))


def wrap(text, keep, prefix=""):
    """Wraps at 100 columns without breaking what `keep` matches (links)."""
    text = re.sub(keep, lambda m: m.group(0).replace(" ", "\0"), text)
    return textwrap.fill(text, 100, initial_indent=prefix, subsequent_indent=prefix,
                         break_long_words=False, break_on_hyphens=False).replace("\0", " ")


def swap(text, pairs, frm, warn=False):
    for pair in pairs:
        if pair[frm] in text:
            text = text.replace(pair[frm], pair[1 - frm])
        elif warn:
            print(f"warning: index text not found, left as is: {pair[frm][:70]!r}", file=sys.stderr)
    return text


def index_folders(readme):
    """Note name -> folder, from the rows of the index's tables."""
    if not readme.exists():
        return {}
    return dict(re.findall(r"^\| \[([^\]]+)\]\(([\w-]+)/README\.md\)", readme.read_text(encoding="utf-8"), re.M))


def convert(vault, docs):
    texts = {p.stem: re.sub(r"\A---\n.*?\n---\n", "", p.read_text(encoding="utf-8"), flags=re.S)
             for p in sorted(vault.glob("*.md"))}
    folders = index_folders(docs / "README.md")
    heads = {name: {norm(h): h for h in headings(text)} for name, text in texts.items()}
    root = docs.parent.parent

    def target(note):
        return docs / ("README.md" if note == INDEX else f"{folders.get(note) or slug(note)}/README.md")

    for name, text in texts.items():
        here = target(name).parent

        def wikilink(m):
            note, _, h = m.group(1).partition("#")
            note = note.split("/")[-1] or name
            shown = m.group(2) if m.group(2) is not None else (h or note)
            if note not in texts:  # game notes live only in the vault
                return shown
            url = "" if note == name else os.path.relpath(target(note), here)
            if h:
                heading = heads[note].get(norm(h))
                if heading is None:
                    print(f"warning: {name}: no heading {h!r} in {note}", file=sys.stderr)
                url += "#" + slug(heading or h)
            return f"[{shown}]({url})"

        def github(m):
            return "(" + os.path.relpath(root / m.group(1), here) + (m.group(2) or "") + ")"

        def status_line(m):
            lines = [line[2:] if line.startswith("> ") else line[1:] for line in m.group(2).splitlines()]
            para = " ".join(["**" + m.group(1).replace(": ", ":** ", 1) + "."] + lines)
            return wrap(para, r"\[[^\]]*\]\([^)]*\)") + "\n"

        def part(s):
            s = re.sub(r"\[\[([^\]|\\]+)(?:\\?\|([^\]]*))?\]\]", wikilink, s)
            s = re.sub(r"\(" + re.escape(GITHUB) + r"(?:blob|tree)/main/([^)#]*)(#[^)]*)?\)", github, s)
            return re.sub(r"^> \[!info\] (.*)\n((?:>.*\n)*)", status_line, s, count=1, flags=re.M)

        if name == INDEX:
            text = swap(text, INDEX_TEXT, 0, warn=True)
        text = outside_fences(swap(text, PHRASES, 0), part).lstrip("\n")
        dest = target(name)
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(text, encoding="utf-8")

    known = {target(name) for name in texts}
    for p in sorted(docs.glob("*/README.md")):
        if p not in known:
            print(f"not in the vault, left as is: {p.relative_to(docs)}", file=sys.stderr)


if __name__ == "__main__":
    from designs_status import guard, save  # here: designs_status imports this module

    args = [a for a in sys.argv[1:] if a != "--force"]
    if not 1 <= len(args) <= 2:
        sys.exit(__doc__)
    vault, docs = Path(args[0]), Path(args[1]) if len(args) == 2 else DOCS
    guard(vault, docs, "docs", "--force" in sys.argv)
    convert(vault, docs)
    save(vault, docs, "vault -> docs")
