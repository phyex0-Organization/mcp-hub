import time
import uuid
from datetime import datetime, timezone
from typing import Any

import httpx
from fastapi import APIRouter, Header, HTTPException, Request, Response
from fastapi.responses import JSONResponse

from app.db import get_db
from app.security import decrypt_secret, hash_mcp_token

router = APIRouter(tags=["mcp-gateway"])


async def _authenticate_mcp_token(authorization: str | None) -> tuple[dict[str, Any], dict[str, Any]]:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Missing Bearer MCP token")
    raw = authorization.removeprefix("Bearer ").strip()
    token_hash = hash_mcp_token(raw)

    db = get_db()
    tok = await db.mcp_tokens.find_one({"token_hash": token_hash})
    if not tok or tok.get("revoked_at") is not None:
        raise HTTPException(status_code=401, detail="Invalid or revoked MCP token")

    now = datetime.now(timezone.utc)
    if tok.get("expires_at") and tok["expires_at"].replace(tzinfo=timezone.utc) < now:
        raise HTTPException(status_code=401, detail="MCP token expired")

    user = await db.users.find_one({"_id": tok["user_id"], "is_active": True})
    if not user:
        raise HTTPException(status_code=401, detail="Token owner inactive")

    await db.mcp_tokens.update_one({"_id": tok["_id"]}, {"$set": {"last_used_at": now}})
    return tok, user


async def _write_audit(
    *,
    session_id: str | None,
    user: dict[str, Any],
    tenant_id: str,
    backend_name: str | None,
    tool_name: str,
    arguments: dict[str, Any],
    duration_ms: int,
    response_chars: int,
    status: str,
    error_message: str | None = None,
) -> None:
    db = get_db()
    await db.audit_logs.insert_one({
        "session_id": session_id,
        "user_id": user["_id"],
        "username": user["username"],
        "tenant_id": tenant_id,
        "backend_name": backend_name,
        "tool_name": tool_name,
        "arguments": arguments,
        "duration_ms": duration_ms,
        "response_chars": response_chars,
        "status": status,
        "error_message": error_message,
        "created_at": datetime.now(timezone.utc),
    })


@router.post("/mcp")
async def mcp_endpoint(
    request: Request,
    response: Response,
    authorization: str | None = Header(default=None),
    mcp_session_id: str | None = Header(default=None, alias="Mcp-Session-Id"),
) -> JSONResponse:
    """Streamable HTTP JSON-RPC 2.0 MCP Gateway with RBAC, Session & Audit."""
    tok, user = await _authenticate_mcp_token(authorization)
    tenant_id = tok["tenant_id"]
    profile_name = tok["profile_name"]
    db = get_db()

    payload = await request.json()
    rpc_id = payload.get("id")
    method = payload.get("method", "")
    params = payload.get("params") or {}
    now = datetime.now(timezone.utc)

    # 1. Initialize & issue/bind Mcp-Session-Id
    if method == "initialize":
        sid = mcp_session_id or str(uuid.uuid4())
        await db.mcp_sessions.update_one(
            {"_id": sid},
            {
                "$set": {"last_seen_at": now},
                "$setOnInsert": {
                    "_id": sid,
                    "user_id": user["_id"],
                    "tenant_id": tenant_id,
                    "active_project": None,
                    "working_set": {"seen_keys": []},
                    "created_at": now,
                },
            },
            upsert=True,
        )
        return JSONResponse(
            content={
                "jsonrpc": "2.0",
                "id": rpc_id,
                "result": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": {"tools": {"listChanged": False}},
                    "serverInfo": {"name": "mcp-hub-router", "version": "0.1.0"},
                },
            },
            headers={"Mcp-Session-Id": sid},
        )

    if mcp_session_id:
        await db.mcp_sessions.update_one(
            {"_id": mcp_session_id},
            {"$set": {"last_seen_at": now}},
        )

    # Load profile allowlist
    profile = await db.tool_profiles.find_one({"_id": profile_name})
    allowed_tools = set((profile or {}).get("allowed_tools", []))

    # 2. Aggregate filtered tools/list from enabled backends
    if method == "tools/list":
        tools: list[dict[str, Any]] = []
        async with httpx.AsyncClient(timeout=10.0) as client:
            async for backend in db.mcp_backends.find({"enabled": True}):
                try:
                    b_headers = {"X-Tenant-Id": tenant_id}
                    b_tok = decrypt_secret(backend.get("auth_token_enc"))
                    if b_tok:
                        b_headers["Authorization"] = f"Bearer {b_tok}"
                    r = await client.post(
                        backend["url"],
                        json={"jsonrpc": "2.0", "id": "list", "method": "tools/list", "params": {}},
                        headers=b_headers,
                    )
                    r.raise_for_status()
                    backend_tools = (r.json().get("result") or {}).get("tools", [])
                    exposed = set(backend.get("exposed_tools", []))
                    for t in backend_tools:
                        t_name = t.get("name")
                        if t_name in allowed_tools and (not exposed or t_name in exposed):
                            tools.append(t)
                except Exception:
                    continue
        return JSONResponse(content={"jsonrpc": "2.0", "id": rpc_id, "result": {"tools": tools}})

    # 3. Route tools/call with RBAC, Session dedup tracking, and Audit
    if method == "tools/call":
        t0 = time.perf_counter()
        tool_name = params.get("name", "")
        arguments = params.get("arguments") or {}

        if tool_name not in allowed_tools:
            await _write_audit(
                session_id=mcp_session_id,
                user=user,
                tenant_id=tenant_id,
                backend_name=None,
                tool_name=tool_name,
                arguments=arguments,
                duration_ms=int((time.perf_counter() - t0) * 1000),
                response_chars=0,
                status="denied",
                error_message=f"Tool '{tool_name}' not allowed in profile '{profile_name}'",
            )
            return JSONResponse(
                content={
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "error": {"code": -32601, "message": f"Tool '{tool_name}' is not permitted"},
                }
            )

        target_backend = await db.mcp_backends.find_one(
            {"enabled": True, "exposed_tools": tool_name}
        )
        if not target_backend:
            return JSONResponse(
                content={
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "error": {"code": -32601, "message": f"No enabled backend serves '{tool_name}'"},
                }
            )

        try:
            b_headers = {
                "X-Tenant-Id": tenant_id,
                "X-User-Id": str(user["_id"]),
                "X-Session-Id": mcp_session_id or "",
            }
            b_tok = decrypt_secret(target_backend.get("auth_token_enc"))
            if b_tok:
                b_headers["Authorization"] = f"Bearer {b_tok}"
            async with httpx.AsyncClient(timeout=30.0) as client:
                r = await client.post(
                    target_backend["url"],
                    json=payload,
                    headers=b_headers,
                )
                r.raise_for_status()
                result_json = r.json()
                resp_text = str(result_json.get("result", ""))
                await _write_audit(
                    session_id=mcp_session_id,
                    user=user,
                    tenant_id=tenant_id,
                    backend_name=target_backend["_id"],
                    tool_name=tool_name,
                    arguments=arguments,
                    duration_ms=int((time.perf_counter() - t0) * 1000),
                    response_chars=len(resp_text),
                    status="ok",
                )
                return JSONResponse(content=result_json)
        except Exception as exc:
            await _write_audit(
                session_id=mcp_session_id,
                user=user,
                tenant_id=tenant_id,
                backend_name=target_backend["_id"],
                tool_name=tool_name,
                arguments=arguments,
                duration_ms=int((time.perf_counter() - t0) * 1000),
                response_chars=0,
                status="error",
                error_message=str(exc),
            )
            return JSONResponse(
                content={
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "error": {"code": -32000, "message": f"Backend error: {exc}"},
                }
            )

    return JSONResponse(
        content={"jsonrpc": "2.0", "id": rpc_id, "result": {}}
    )
