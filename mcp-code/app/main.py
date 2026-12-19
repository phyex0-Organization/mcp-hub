import json
from pathlib import Path
from typing import Any

from fastapi import FastAPI, Header, Request
from fastapi.responses import JSONResponse
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")
    tenants_root: str = "/data/tenants"


settings = Settings()
app = FastAPI(title="MCP Code Service", version="0.1.0")

TOOLS = [
    {
        "name": "search_symbol",
        "description": "Search classes, methods, or files across indexed Git repos and Nexus/JFrog JAR/NPM dependencies.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string"},
                "scope": {"type": "string", "enum": ["all", "repo", "lib"], "default": "all"},
                "limit": {"type": "integer", "default": 10},
            },
            "required": ["query"],
        },
    },
    {
        "name": "get_symbol_api",
        "description": "Get compact API signature (methods, fields, annotations) for a class/symbol from a repo or JAR/NPM package.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "fqcn": {"type": "string", "description": "Class or symbol name / FQCN"},
            },
            "required": ["fqcn"],
        },
    },
    {
        "name": "query_code_graph",
        "description": "Traverse call/import/dependency edges around a node in the codebase graph.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "node_id": {"type": "string"},
                "limit": {"type": "integer", "default": 20},
            },
            "required": ["node_id"],
        },
    },
    {
        "name": "find_usages",
        "description": "Find which repo files and modules import or use a given class/symbol (including JAR/NPM symbols).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "fqcn": {"type": "string"},
            },
            "required": ["fqcn"],
        },
    },
]


def _load_json(path: Path, default: Any) -> Any:
    if not path.exists():
        return default
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return default


def _code_dir(tenant_id: str) -> Path:
    return Path(settings.tenants_root) / tenant_id / "code"


def _search_symbol(tenant_id: str, query: str, scope: str, limit: int) -> list[dict[str, Any]]:
    q = query.lower()
    results: list[dict[str, Any]] = []
    base = _code_dir(tenant_id)

    if scope in ("all", "repo"):
        graph = _load_json(base / "graph.json", {"nodes": []})
        for n in graph.get("nodes", []):
            nid = str(n.get("id", ""))
            label = str(n.get("label", nid))
            if q in nid.lower() or q in label.lower():
                results.append({"source": "repo", "id": nid, "label": label, "kind": n.get("kind", "node"), "repo": n.get("repo")})
                if len(results) >= limit:
                    return results

    if scope in ("all", "lib"):
        libs = _load_json(base / "libs_index.json", {"symbols": {}})
        for fqcn, meta in libs.get("symbols", {}).items():
            if q in fqcn.lower():
                results.append({"source": "lib", "id": fqcn, "artifact": meta.get("artifact"), "kind": meta.get("kind", "class")})
                if len(results) >= limit:
                    return results

    return results


def _get_symbol_api(tenant_id: str, fqcn: str) -> dict[str, Any] | None:
    base = _code_dir(tenant_id)
    libs = _load_json(base / "libs_index.json", {"symbols": {}})
    symbols = libs.get("symbols", {})
    if fqcn in symbols:
        return {"fqcn": fqcn, **symbols[fqcn]}
    # Suffix match for short class names
    q = fqcn.lower()
    for k, v in symbols.items():
        if k.lower().endswith("." + q) or k.lower() == q:
            return {"fqcn": k, **v}

    graph = _load_json(base / "graph.json", {"nodes": []})
    for n in graph.get("nodes", []):
        if str(n.get("id", "")).lower().endswith(q):
            return n
    return None


def _query_graph(tenant_id: str, node_id: str, limit: int) -> dict[str, Any]:
    graph = _load_json(_code_dir(tenant_id) / "graph.json", {"nodes": [], "links": []})
    edges = graph.get("links", graph.get("edges", []))
    neighbors = [
        e for e in edges
        if e.get("source") == node_id or e.get("target") == node_id
    ][:limit]
    return {"node_id": node_id, "edges": neighbors}


def _find_usages(tenant_id: str, fqcn: str) -> list[dict[str, Any]]:
    graph = _load_json(_code_dir(tenant_id) / "graph.json", {"links": []})
    edges = graph.get("links", graph.get("edges", []))
    q = fqcn.lower()
    hits = []
    for e in edges:
        target = str(e.get("target", ""))
        if q in target.lower():
            hits.append(e)
    return hits[:50]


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

        if name == "search_symbol":
            res = _search_symbol(x_tenant_id, args["query"], args.get("scope", "all"), int(args.get("limit", 10)))
            return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {"content": [{"type": "text", "text": json.dumps(res, ensure_ascii=False)}], "items": res}})

        if name == "get_symbol_api":
            res = _get_symbol_api(x_tenant_id, args["fqcn"])
            text = json.dumps(res, ensure_ascii=False) if res else "Symbol not found."
            return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {"content": [{"type": "text", "text": text}], "symbol": res}})

        if name == "query_code_graph":
            res = _query_graph(x_tenant_id, args["node_id"], int(args.get("limit", 20)))
            return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {"content": [{"type": "text", "text": json.dumps(res, ensure_ascii=False)}], "graph": res}})

        if name == "find_usages":
            res = _find_usages(x_tenant_id, args["fqcn"])
            return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {"content": [{"type": "text", "text": json.dumps(res, ensure_ascii=False)}], "usages": res}})

        return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "error": {"code": -32601, "message": f"Unknown tool: {name}"}})

    return JSONResponse({"jsonrpc": "2.0", "id": rpc_id, "result": {}})
