import sqlite3
from pathlib import Path
from typing import Any

from fastapi import FastAPI, Header, Request
from fastapi.responses import JSONResponse
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")
    tenants_root: str = "/data/tenants"


settings = Settings()
app = FastAPI(title="MCP Docs Service", version="0.1.0")

TOOLS = [
    {
        "name": "search_docs",
        "description": "Search Word, PDF, and Markdown documents (specs, analysis, architecture docs) by keyword. Returns only titles, section paths, and short snippets.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string", "description": "Search keywords"},
                "limit": {"type": "integer", "default": 5},
            },
            "required": ["query"],
        },
    },
    {
        "name": "get_doc_section",
        "description": "Fetch the full markdown content of a specific document section returned by search_docs.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "doc_id": {"type": "string"},
                "section_id": {"type": "string"},
            },
            "required": ["doc_id", "section_id"],
        },
    },
    {
        "name": "search_tech_docs",
        "description": "Search versioned framework/technology docs (e.g. spring-boot:3.4).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string"},
                "tech_tag": {"type": "string", "description": "Optional tag like spring-boot:3.4"},
                "limit": {"type": "integer", "default": 5},
            },
            "required": ["query"],
        },
    },
]


def _get_conn(tenant_id: str) -> sqlite3.Connection | None:
    db_path = Path(settings.tenants_root) / tenant_id / "docs" / "docs.db"
    if not db_path.exists():
        return None
    conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    conn.row_factory = sqlite3.Row
    return conn


def _search_fts(tenant_id: str, query: str, tech_tag: str | None, limit: int) -> list[dict[str, Any]]:
    conn = _get_conn(tenant_id)
    if conn is None:
        return []
    try:
        sql = """
            SELECT d.doc_id, d.title, d.source_path, d.tech_tag,
                   s.section_id, s.heading_path,
                   snippet(sections_fts, 2, '[', ']', '...', 24) AS snippet
            FROM sections_fts
            JOIN doc_sections s ON s.rowid = sections_fts.rowid
            JOIN documents d ON d.doc_id = s.doc_id
            WHERE sections_fts MATCH ?
        """
        params: list[Any] = [query]
        if tech_tag == "*":
            sql += " AND d.tech_tag IS NOT NULL AND d.tech_tag != ''"
        elif tech_tag:
            sql += " AND d.tech_tag = ?"
            params.append(tech_tag)
        else:
            sql += " AND (d.tech_tag IS NULL OR d.tech_tag = '')"
        sql += " ORDER BY bm25(sections_fts) LIMIT ?"
        params.append(limit)
        rows = conn.execute(sql, params).fetchall()
        return [dict(r) for r in rows]
    except sqlite3.OperationalError:
        return []
    finally:
        conn.close()


def _get_section(tenant_id: str, doc_id: str, section_id: str) -> dict[str, Any] | None:
    conn = _get_conn(tenant_id)
    if conn is None:
        return None
    try:
        row = conn.execute(
            """
            SELECT d.doc_id, d.title, d.source_path, s.section_id, s.heading_path, s.content
            FROM doc_sections s
            JOIN documents d ON d.doc_id = s.doc_id
            WHERE s.doc_id = ? AND s.section_id = ?
            """,
            (doc_id, section_id),
        ).fetchone()
        return dict(row) if row else None
    finally:
        conn.close()


@app.get("/health")
async def health() -> dict[str, str]:
    return {"status": "ok"}


@app.post("/mcp")
async def mcp_endpoint(
    request: Request,
    x_tenant_id: str = Header(default="default", alias="X-Tenant-Id"),
) -> JSONResponse:
    payload = await request.json()
    rpc_id = payload.get("id")
    method = payload.get("method", "")
    params = payload.get("params") or {}

    if method == "tools/list":
        return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {"tools": TOOLS}})

    if method == "tools/call":
        name = params.get("name")
        args = params.get("arguments") or {}

        if name == "search_docs":
            hits = _search_fts(x_tenant_id, args["query"], None, int(args.get("limit", 5)))
            return JSONResponse({
                "jsonrpc": "2.0",
                "id": rpc_id,
                "result": {"content": [{"type": "text", "text": str(hits)}], "hits": hits},
            })

        if name == "search_tech_docs":
            hits = _search_fts(x_tenant_id, args["query"], args.get("tech_tag") or "*", int(args.get("limit", 5)))
            return JSONResponse({
                "jsonrpc": "2.0",
                "id": rpc_id,
                "result": {"content": [{"type": "text", "text": str(hits)}], "hits": hits},
            })

        if name == "get_doc_section":
            sec = _get_section(x_tenant_id, args["doc_id"], args["section_id"])
            text = sec["content"] if sec else "Section not found."
            return JSONResponse({
                "jsonrpc": "2.0",
                "id": rpc_id,
                "result": {"content": [{"type": "text", "text": text}], "section": sec},
            })

        return JSONResponse({
            "jsonrpc": "2.0",
            "id": rpc_id,
            "error": {"code": -32601, "message": f"Unknown tool: {name}"},
        })

    return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {}})
