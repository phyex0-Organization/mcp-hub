import hashlib
import re
import sqlite3
from pathlib import Path

import fitz  # PyMuPDF
from docx import Document as DocxDocument

SUPPORTED_EXTS = {".md", ".markdown", ".txt", ".pdf", ".docx"}


def _ensure_schema(conn: sqlite3.Connection) -> None:
    conn.executescript(
        """
        CREATE TABLE IF NOT EXISTS documents (
            doc_id TEXT PRIMARY KEY,
            title TEXT NOT NULL,
            source_path TEXT NOT NULL,
            tech_tag TEXT DEFAULT '',
            content_hash TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS doc_sections (
            rowid INTEGER PRIMARY KEY AUTOINCREMENT,
            doc_id TEXT NOT NULL,
            section_id TEXT NOT NULL,
            heading_path TEXT NOT NULL,
            content TEXT NOT NULL,
            UNIQUE(doc_id, section_id)
        );
        CREATE VIRTUAL TABLE IF NOT EXISTS sections_fts USING fts5(
            doc_id UNINDEXED,
            heading_path,
            content,
            content='doc_sections',
            content_rowid='rowid'
        );
        """
    )


def _extract_markdown(path: Path) -> str:
    ext = path.suffix.lower()
    if ext in {".md", ".markdown", ".txt"}:
        return path.read_text(encoding="utf-8", errors="ignore")
    if ext == ".pdf":
        doc = fitz.open(path)
        pages = [f"## Sayfa {i + 1}\n\n{page.get_text('text')}" for i, page in enumerate(doc)]
        return "\n\n".join(pages)
    if ext == ".docx":
        doc = DocxDocument(path)
        lines: list[str] = []
        for p in doc.paragraphs:
            style = (p.style.name or "").lower()
            text = p.text.strip()
            if not text:
                continue
            if "heading 1" in style:
                lines.append(f"# {text}")
            elif "heading 2" in style:
                lines.append(f"## {text}")
            elif "heading 3" in style:
                lines.append(f"### {text}")
            else:
                lines.append(text)
        for tbl in doc.tables:
            for idx, row in enumerate(tbl.rows):
                cells = [c.text.strip().replace("\n", " ") for c in row.cells]
                lines.append("| " + " | ".join(cells) + " |")
                if idx == 0:
                    lines.append("| " + " | ".join(["---"] * len(cells)) + " |")
        return "\n".join(lines)
    return ""


def _split_sections(md_text: str, fallback_title: str) -> list[tuple[str, str, str]]:
    """Split markdown into (section_id, heading_path, content) tuples."""
    sections: list[tuple[str, str, str]] = []
    current_heading = fallback_title
    buf: list[str] = []
    sec_idx = 0

    for line in md_text.splitlines():
        m = re.match(r"^(#{1,3})\s+(.+)$", line)
        if m:
            if buf:
                sections.append((f"s{sec_idx}", current_heading, "\n".join(buf).strip()))
                sec_idx += 1
                buf = []
            current_heading = m.group(2).strip()
        buf.append(line)

    if buf:
        sections.append((f"s{sec_idx}", current_heading, "\n".join(buf).strip()))

    return [s for s in sections if s[2]]


def index_document_file(tenants_root: Path, tenant_id: str, file_path: Path, tech_tag: str = "") -> bool:
    """Parse and index a single document into tenant's SQLite FTS5 DB. Returns True if updated."""
    if not file_path.is_file() or file_path.suffix.lower() not in SUPPORTED_EXTS:
        return False

    raw_bytes = file_path.read_bytes()
    content_hash = hashlib.sha256(raw_bytes).hexdigest()
    doc_id = hashlib.sha1(str(file_path).encode("utf-8")).hexdigest()[:16]

    db_dir = tenants_root / tenant_id / "docs"
    db_dir.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(db_dir / "docs.db")
    try:
        _ensure_schema(conn)
        existing = conn.execute("SELECT content_hash FROM documents WHERE doc_id = ?", (doc_id,)).fetchone()
        if existing and existing[0] == content_hash:
            return False

        md_text = _extract_markdown(file_path)
        if not md_text.strip():
            return False

        sections = _split_sections(md_text, file_path.stem)
        # Remove old FTS & section rows for this doc
        old_rows = conn.execute("SELECT rowid, heading_path, content FROM doc_sections WHERE doc_id = ?", (doc_id,)).fetchall()
        for r_id, h_path, c_text in old_rows:
            conn.execute("INSERT INTO sections_fts(sections_fts, rowid, doc_id, heading_path, content) VALUES('delete', ?, ?, ?, ?)", (r_id, doc_id, h_path, c_text))
        conn.execute("DELETE FROM doc_sections WHERE doc_id = ?", (doc_id,))

        conn.execute(
            "INSERT OR REPLACE INTO documents(doc_id, title, source_path, tech_tag, content_hash) VALUES (?, ?, ?, ?, ?)",
            (doc_id, file_path.name, str(file_path), tech_tag, content_hash),
        )
        for sec_id, h_path, sec_content in sections:
            cur = conn.execute(
                "INSERT INTO doc_sections(doc_id, section_id, heading_path, content) VALUES (?, ?, ?, ?)",
                (doc_id, sec_id, h_path, sec_content),
            )
            conn.execute(
                "INSERT INTO sections_fts(rowid, doc_id, heading_path, content) VALUES (?, ?, ?, ?)",
                (cur.lastrowid, doc_id, h_path, sec_content),
            )
        conn.commit()
        return True
    finally:
        conn.close()


def index_directory(tenants_root: Path, tenant_id: str, directory: Path, tech_tag: str = "") -> int:
    if not directory.exists():
        return 0
    count = 0
    for p in directory.rglob("*"):
        if p.is_file() and p.suffix.lower() in SUPPORTED_EXTS:
            if index_document_file(tenants_root, tenant_id, p, tech_tag=tech_tag):
                count += 1
    return count
