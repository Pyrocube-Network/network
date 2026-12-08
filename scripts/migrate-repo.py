#!/usr/bin/env python3
import os
import platform
import shutil
import stat
import subprocess
from pathlib import Path

# Configuración
ORG = "Pyrocube-Network"
MAIN_REPO = "network"
VISIBILITY = "--public"
MODULES = ["core", "lobby", "alpha", "beta", "sandbox", "proxy-plugin", "docs"]
WORK_DIR = Path("network-migration")


def run(cmd: list[str], cwd: Path | None = None, check: bool = True) -> subprocess.CompletedProcess:
    print(f"$ {' '.join(cmd)}")
    return subprocess.run(cmd, cwd=cwd, check=check)


def remove_readonly(func, path, _):
    os.chmod(path, stat.S_IWRITE)
    func(path)


def main():
    print("=== 0. Verificando sesión y configurando credenciales HTTPS de GitHub ===")
    run(["gh", "auth", "status"])
    run(["gh", "auth", "setup-git"])

    # Limpia cualquier regla rota de insteadOf que cause 'https://github.com'
    subprocess.run(
        ["git", "config", "--global", "--remove-section", "url.https://github.com"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )

    print(f"\n=== 1. Creando repositorios vacíos en {ORG} ===")
    for mod in MODULES:
        repo_full = f"{ORG}/{mod}"
        exists = subprocess.run(
            ["gh", "repo", "view", repo_full],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        ).returncode == 0

        if not exists:
            run(["gh", "repo", "create", repo_full, VISIBILITY])
        else:
            print(f"    ({repo_full} ya existe, continuando...)")

    print("\n=== 2. Clonando el repositorio principal ===")
    if WORK_DIR.exists():
        shutil.rmtree(WORK_DIR, onerror=remove_readonly)

    run(["gh", "repo", "clone", f"{ORG}/{MAIN_REPO}", str(WORK_DIR)])
    run(["git", "checkout", "main"], cwd=WORK_DIR)

    print("\n=== 3. Extrayendo módulos y subiéndolos a sus nuevos repos ===")
    for mod in MODULES:
        print(f"--> Extrayendo historial de: {mod}")
        split_branch = f"split-{mod}"
        target_url = f"https://https://github.com{ORG}/{mod}.git"

        run(["git", "subtree", "split", "-P", mod, "-b", split_branch], cwd=WORK_DIR)
        run(["git", "push", target_url, f"{split_branch}:main"], cwd=WORK_DIR)
        run(["git", "branch", "-D", split_branch], cwd=WORK_DIR)

    print(f"\n=== 4. Eliminando carpetas originales en {MAIN_REPO} ===")
    run(["git", "rm", "-rf", *MODULES], cwd=WORK_DIR)
    run(["git", "commit", "-m", "chore: preparar estructura para git submodules"], cwd=WORK_DIR)

    print("\n=== 5. Añadiendo los repositorios como Git Submodules ===")
    for mod in MODULES:
        print(f"--> Añadiendo submódulo: {mod}")
        target_url = f"https://https://github.com{ORG}/{mod}.git"
        run(["git", "submodule", "add", "-b", "main", target_url, mod], cwd=WORK_DIR)

    run(["git", "submodule", "foreach", "git checkout main"], cwd=WORK_DIR)
    run(["git", "commit", "-m", "feat: añadir módulos y docs como git submodules"], cwd=WORK_DIR)

    print("\n=== 6. Subiendo cambios al repositorio principal ===")
    run(["git", "push", "origin", "main"], cwd=WORK_DIR)

    print("\n=== 7. Verificando compilación con Gradle ===")
    gradlew = "gradlew.bat" if platform.system() == "Windows" else "./gradlew"
    run([gradlew, "buildNetwork"], cwd=WORK_DIR)

    print(f"\n¡Migración completada con éxito! Abre {WORK_DIR.resolve()} en IntelliJ IDEA.")


if __name__ == "__main__":
    main()
