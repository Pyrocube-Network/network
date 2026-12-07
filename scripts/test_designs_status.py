#!/usr/bin/env python3
"""The sync record of designs_status.py, on throwaway folders. Run: python3 scripts/test_designs_status.py"""
import tempfile
from pathlib import Path

from designs_status import changes, guard, read, save, status

with tempfile.TemporaryDirectory() as tmp:
    vault, docs = Path(tmp, "vault"), Path(tmp, "docs")
    vault.mkdir()
    (docs / "hud").mkdir(parents=True)
    (vault / "HUD.md").write_text("a")
    (docs / "README.md").write_text("index")
    (docs / "hud" / "README.md").write_text("a")
    assert status(vault, docs) == 1  # nothing recorded yet

    save(vault, docs, "vault -> docs")
    record = read(docs)
    assert record["version"] == 1 and status(vault, docs) == 0

    (vault / "HUD.md").write_text("b")
    (vault / "New.md").write_text("n")
    assert changes(record, vault, "vault") == {"HUD.md": "changed", "New.md": "new"}
    assert status(vault, docs) == 1
    guard(vault, docs, "docs", force=False)  # docs untouched: vault -> docs may run
    try:
        guard(vault, docs, "vault", force=False)
        raise AssertionError("the guard let edited notes be overwritten")
    except SystemExit:
        pass
    guard(vault, docs, "vault", force=True)

    (docs / "hud" / "README.md").unlink()
    assert changes(record, docs, "docs") == {"hud/README.md": "deleted"}
    save(vault, docs, "docs -> vault")
    assert read(docs)["version"] == 2 and status(vault, docs) == 0
print("ok")
