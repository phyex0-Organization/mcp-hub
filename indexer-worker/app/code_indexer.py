import json
import re
import subprocess
import zipfile
from pathlib import Path
from typing import Any
from urllib.parse import urlparse, urlunparse

CODE_EXTS = {".java", ".kt", ".ts", ".tsx", ".js", ".py", ".sql", ".yml", ".yaml"}
JAVA_IMPORT_RE = re.compile(r"^\s*import\s+(?:static\s+)?([a-zA-Z0-9_.*]+)\s*;", re.MULTILINE)
TS_IMPORT_RE = re.compile(r"""import\s+.*?\s+from\s+['"]([^'"]+)['"]""", re.MULTILINE)


def _auth_git_url(url: str, token: str | None) -> str:
    if not token or not url.startswith("http"):
        return url
    parsed = urlparse(url)
    netloc = f"x-access-token:{token}@{parsed.netloc}"
    return urlunparse((parsed.scheme, netloc, parsed.path, parsed.params, parsed.query, parsed.fragment))


def sync_git_repo(repo_dir: Path, url: str, branch: str, token: str | None) -> None:
    auth_url = _auth_git_url(url, token)
    if (repo_dir / ".git").exists():
        subprocess.run(["git", "-C", str(repo_dir), "fetch", "--all", "--prune"], check=True)
        subprocess.run(["git", "-C", str(repo_dir), "checkout", branch], check=True)
        subprocess.run(["git", "-C", str(repo_dir), "pull", "origin", branch], check=True)
    else:
        repo_dir.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["git", "clone", "--depth", "1", "-b", branch, auth_url, str(repo_dir)], check=True)


def extract_jar_api(jar_path: Path, artifact_coord: str, symbols_out: dict[str, Any]) -> None:
    """Extract public class/method signatures from a JAR using javap without unpacking it to disk."""
    with zipfile.ZipFile(jar_path, "r") as zf:
        class_names = [
            name[:-6].replace("/", ".")
            for name in zf.namelist()
            if name.endswith(".class") and "$" not in name and not name.endswith("package-info.class")
        ]
    # Batch javap calls (chunks of 50 classes)
    for i in range(0, len(class_names), 50):
        batch = class_names[i : i + 50]
        proc = subprocess.run(
            ["javap", "-public", "-cp", str(jar_path), *batch],
            capture_output=True,
            text=True,
        )
        if proc.returncode != 0:
            continue
        current_fqcn: str | None = None
        lines: list[str] = []
        for line in proc.stdout.splitlines():
            m = re.search(r"\b(?:class|interface|enum|record)\s+([a-zA-Z0-9_.$]+)", line)
            if m and not line.startswith("  "):
                if current_fqcn and lines:
                    symbols_out[current_fqcn] = {
                        "artifact": artifact_coord,
                        "kind": "java_type",
                        "signature": "\n".join(lines[:60]),
                    }
                current_fqcn = m.group(1)
                lines = [line]
            elif current_fqcn is not None:
                lines.append(line)
        if current_fqcn and lines:
            symbols_out[current_fqcn] = {
                "artifact": artifact_coord,
                "kind": "java_type",
                "signature": "\n".join(lines[:60]),
            }


def build_tenant_code_index(tenants_root: Path, tenant_id: str) -> dict[str, int]:
    """Scan cloned repos and fetched JARs to produce graph.json and libs_index.json with cross-links."""
    base = tenants_root / tenant_id
    repos_root = base / "repos"
    jars_root = base / "jars"
    code_dir = base / "code"
    code_dir.mkdir(parents=True, exist_ok=True)

    # 1. Index JARs if present
    lib_symbols: dict[str, Any] = {}
    if jars_root.exists():
        for jar in jars_root.rglob("*.jar"):
            if jar.name.endswith("-sources.jar") or jar.name.endswith("-javadoc.jar"):
                continue
            extract_jar_api(jar, jar.stem, lib_symbols)

    (code_dir / "libs_index.json").write_text(
        json.dumps({"symbols": lib_symbols}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    # 2. Scan source files & build graph + cross-links
    nodes: list[dict[str, Any]] = []
    links: list[dict[str, Any]] = []

    if repos_root.exists():
        for repo_dir in repos_root.iterdir():
            if not repo_dir.is_dir():
                continue
            repo_name = repo_dir.name
            for fpath in repo_dir.rglob("*"):
                if not fpath.is_file() or fpath.suffix.lower() not in CODE_EXTS:
                    continue
                if any(part in {".git", "node_modules", "target", "build"} for part in fpath.parts):
                    continue
                rel = f"{repo_name}/{fpath.relative_to(repo_dir)}"
                nodes.append({"id": rel, "label": fpath.name, "kind": fpath.suffix.lstrip("."), "repo": repo_name})

                text = fpath.read_text(encoding="utf-8", errors="ignore")
                if fpath.suffix == ".java" or fpath.suffix == ".kt":
                    for imp in JAVA_IMPORT_RE.findall(text):
                        edge_type = "USES_LIB_SYMBOL" if imp in lib_symbols else "IMPORTS"
                        links.append({"source": rel, "target": imp, "type": edge_type})
                elif fpath.suffix in {".ts", ".tsx", ".js"}:
                    for imp in TS_IMPORT_RE.findall(text):
                        links.append({"source": rel, "target": imp, "type": "IMPORTS"})

    (code_dir / "graph.json").write_text(
        json.dumps({"nodes": nodes, "links": links}, ensure_ascii=False),
        encoding="utf-8",
    )
    return {"nodes": len(nodes), "links": len(links), "lib_symbols": len(lib_symbols)}
