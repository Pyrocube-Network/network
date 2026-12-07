#!/usr/bin/env python3
"""Says which design sync script to run: what changed in the vault and in docs/designs since the last sync.

    scripts/designs_status.py "<vault>/Pyrocube Network/designs" [docs/designs]

Every run of obsidian_to_docs.py or docs_to_obsidian.py writes docs/designs/.sync.json: a version
number that goes up by one per sync, when and in which direction it ran, and the hash of every file
on both sides. A side whose files no longer match those hashes was edited since, so it is the source
of the next sync. Both scripts refuse to overwrite a side edited since the last sync unless given
--force. Exit status: 0 when nothing changed, 1 otherwise.
"""
import datetime
import hashlib
import json
import sys
from pathlib import Path

from obsidian_to_docs import DOCS

RECORD = ".sync.json"


def files(folder, side):
    """Hash of every file a sync reads or writes on one side, by path relative to the folder."""
    paths = folder.glob("*.md") if side == "vault" else [folder / "README.md", *folder.glob("*/README.md")]
    return {p.relative_to(folder).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()[:12]
            for p in sorted(paths) if p.exists()}


def read(docs):
    path = docs / RECORD
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else None


def changes(record, folder, side):
    """What changed on one side since the record: file -> changed, new or deleted."""
    then, now = record[side], files(folder, side)
    return {f: "new" if f not in then else "deleted" if f not in now else "changed"
            for f in sorted(then.keys() | now.keys()) if then.get(f) != now.get(f)}


def save(vault, docs, direction):
    """Records a sync that has just run."""
    version = (read(docs) or {"version": 0})["version"] + 1
    record = {"version": version, "synced": datetime.datetime.now().isoformat(timespec="minutes"),
              "direction": direction, "vault": files(vault, "vault"), "docs": files(docs, "docs")}
    (docs / RECORD).write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    print(f"sync {version} done ({direction})")


def guard(vault, docs, target, force):
    """Stops a sync that would overwrite what was edited on its target side since the last sync."""
    record = read(docs)
    if record is None or force:
        return
    edited = changes(record, vault if target == "vault" else docs, target)
    if edited:
        sys.exit(f"the {target} side was edited since sync {record['version']} ({', '.join(edited)}). "
                 "See scripts/designs_status.py, or pass --force to overwrite it.")


def status(vault, docs):
    if not vault.is_dir():
        sys.exit(f"no vault folder: {vault}")
    tail = f' "{vault}"' + ("" if docs == DOCS else f' "{docs}"')
    record = read(docs)
    if record is None:
        print(f"no sync recorded yet ({docs / RECORD}). Run the script whose side is right:\n"
              f"  vault -> docs: scripts/obsidian_to_docs.py{tail}\n"
              f"  docs -> vault: scripts/docs_to_obsidian.py{tail}")
        return 1
    print(f"last sync: {record['version']}, {record['synced']}, {record['direction']}")
    edits = {side: changes(record, vault if side == "vault" else docs, side) for side in ("vault", "docs")}
    for side, edited in edits.items():
        for f, what in edited.items():
            print(f"  {side}: {what} {f}")
    if edits["vault"] and edits["docs"]:
        print("both sides were edited: copy the edits of one side into the other by hand, then run the "
              "script from the side that has them all with --force")
    elif edits["vault"]:
        print(f"run: scripts/obsidian_to_docs.py{tail}")
    elif edits["docs"]:
        print(f"run: scripts/docs_to_obsidian.py{tail}")
    else:
        print("in sync, nothing to run")
        return 0
    return 1


if __name__ == "__main__":
    if not 2 <= len(sys.argv) <= 3:
        sys.exit(__doc__)
    sys.exit(status(Path(sys.argv[1]), Path(sys.argv[2]) if len(sys.argv) == 3 else DOCS))
