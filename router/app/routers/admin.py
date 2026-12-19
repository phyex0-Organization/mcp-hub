from datetime import datetime, timedelta, timezone
from typing import Any

from bson import ObjectId
from fastapi import APIRouter, Depends, HTTPException, Query, status
from pydantic import BaseModel, Field

from app.config import settings
from app.db import get_db
from app.deps import get_current_user, require_admin
from app.security import decrypt_secret, encrypt_secret, generate_mcp_token, hash_password

router = APIRouter(prefix="/api", tags=["admin"])


# ---------- Tenants ----------

class TenantCreate(BaseModel):
    id: str = Field(..., pattern=r"^[a-z0-9-]+$")
    display_name: str
    isolation_mode: str = "physical"
    git_token: str | None = None
    nexus_token: str | None = None
    git_sources: list[dict[str, Any]] = []
    package_registries: list[dict[str, Any]] = []
    doc_sources: list[dict[str, Any]] = []


@router.get("/tenants")
async def list_tenants(_: dict = Depends(require_admin)) -> list[dict[str, Any]]:
    db = get_db()
    rows = []
    async for t in db.tenants.find().sort("_id", 1):
        rows.append({
            "id": t["_id"],
            "display_name": t.get("display_name"),
            "isolation_mode": t.get("isolation_mode", "physical"),
            "has_git_cred": bool(t.get("git_cred_enc")),
            "has_nexus_cred": bool(t.get("nexus_cred_enc")),
            "git_sources": t.get("git_sources", []),
            "package_registries": t.get("package_registries", []),
            "doc_sources": t.get("doc_sources", []),
        })
    return rows


@router.post("/tenants", status_code=status.HTTP_201_CREATED)
async def create_or_update_tenant(body: TenantCreate, _: dict = Depends(require_admin)) -> dict[str, Any]:
    db = get_db()
    now = datetime.now(timezone.utc)
    update: dict[str, Any] = {
        "display_name": body.display_name,
        "isolation_mode": body.isolation_mode,
        "git_sources": body.git_sources,
        "package_registries": body.package_registries,
        "doc_sources": body.doc_sources,
        "updated_at": now,
    }
    if body.git_token is not None:
        update["git_cred_enc"] = encrypt_secret(body.git_token)
    if body.nexus_token is not None:
        update["nexus_cred_enc"] = encrypt_secret(body.nexus_token)

    await db.tenants.update_one(
        {"_id": body.id},
        {"$set": update, "$setOnInsert": {"created_at": now}},
        upsert=True,
    )
    return {"id": body.id, "status": "saved"}


# ---------- Users & LLM Env ----------

class LlmEnvPayload(BaseModel):
    provider: str = "openai-compatible"
    base_url: str | None = None
    model: str | None = None
    api_key: str | None = None
    extra_env: dict[str, str] = {}


class UserCreate(BaseModel):
    username: str = Field(..., min_length=2, max_length=64)
    password: str = Field(..., min_length=4)
    role: str = "developer"
    tenant_id: str | None = None
    llm_env: LlmEnvPayload | None = None


@router.get("/users")
async def list_users(_: dict = Depends(require_admin)) -> list[dict[str, Any]]:
    db = get_db()
    rows = []
    async for u in db.users.find().sort("username", 1):
        llm = dict(u.get("llm_env") or {})
        if "api_key_enc" in llm:
            llm["has_api_key"] = bool(llm.pop("api_key_enc"))
        rows.append({
            "id": str(u["_id"]),
            "username": u["username"],
            "role": u["role"],
            "tenant_id": u.get("tenant_id"),
            "is_active": u.get("is_active", True),
            "llm_env": llm,
            "created_at": u.get("created_at"),
        })
    return rows


@router.post("/users", status_code=status.HTTP_201_CREATED)
async def create_user(body: UserCreate, _: dict = Depends(require_admin)) -> dict[str, Any]:
    db = get_db()
    if body.tenant_id:
        if not await db.tenants.find_one({"_id": body.tenant_id}):
            raise HTTPException(status_code=400, detail=f"Tenant '{body.tenant_id}' not found")

    llm_doc: dict[str, Any] = {}
    if body.llm_env:
        llm_doc = {
            "provider": body.llm_env.provider,
            "base_url": body.llm_env.base_url,
            "model": body.llm_env.model,
            "api_key_enc": encrypt_secret(body.llm_env.api_key),
            "extra_env": body.llm_env.extra_env,
        }

    doc = {
        "username": body.username,
        "password_hash": hash_password(body.password),
        "role": body.role,
        "tenant_id": body.tenant_id,
        "is_active": True,
        "llm_env": llm_doc,
        "created_at": datetime.now(timezone.utc),
    }
    try:
        res = await db.users.insert_one(doc)
    except Exception as exc:
        raise HTTPException(status_code=409, detail=f"Username already exists: {exc}")
    return {"id": str(res.inserted_id), "username": body.username}


@router.put("/users/{username}/llm-env")
async def update_user_llm_env(
    username: str,
    body: LlmEnvPayload,
    current: dict = Depends(get_current_user),
) -> dict[str, Any]:
    if current["role"] != "admin" and current["username"] != username:
        raise HTTPException(status_code=403, detail="Forbidden")
    db = get_db()
    existing = await db.users.find_one({"username": username})
    if not existing:
        raise HTTPException(status_code=404, detail="User not found")

    prev_enc = (existing.get("llm_env") or {}).get("api_key_enc")
    llm_doc = {
        "provider": body.provider,
        "base_url": body.base_url,
        "model": body.model,
        "api_key_enc": encrypt_secret(body.api_key) if body.api_key is not None else prev_enc,
        "extra_env": body.extra_env,
    }
    await db.users.update_one({"username": username}, {"$set": {"llm_env": llm_doc}})
    return {"username": username, "status": "updated"}


@router.delete("/users/{username}")
async def deactivate_user(username: str, current: dict = Depends(require_admin)) -> dict[str, Any]:
    if current["username"] == username:
        raise HTTPException(status_code=400, detail="Cannot delete yourself")
    db = get_db()
    res = await db.users.update_one({"username": username}, {"$set": {"is_active": False}})
    if res.matched_count == 0:
        raise HTTPException(status_code=404, detail="User not found")
    return {"username": username, "is_active": False}


# ---------- MCP Tokens ----------

class TokenCreate(BaseModel):
    name: str
    username: str | None = None
    tenant_id: str | None = None
    profile_name: str = "backend-dev"
    expires_days: int | None = 90


@router.get("/tokens")
async def list_tokens(current: dict = Depends(get_current_user)) -> list[dict[str, Any]]:
    db = get_db()
    query = {} if current["role"] == "admin" else {"user_id": current["_id"]}
    rows = []
    async for tok in db.mcp_tokens.find(query).sort("created_at", -1):
        rows.append({
            "id": str(tok["_id"]),
            "name": tok["name"],
            "token_prefix": tok["token_prefix"],
            "tenant_id": tok["tenant_id"],
            "profile_name": tok["profile_name"],
            "revoked_at": tok.get("revoked_at"),
            "expires_at": tok.get("expires_at"),
            "last_used_at": tok.get("last_used_at"),
            "created_at": tok.get("created_at"),
        })
    return rows


@router.post("/tokens", status_code=status.HTTP_201_CREATED)
async def create_token(body: TokenCreate, current: dict = Depends(get_current_user)) -> dict[str, Any]:
    db = get_db()
    target_user = current
    if body.username and body.username != current["username"]:
        if current["role"] != "admin":
            raise HTTPException(status_code=403, detail="Only admin can issue tokens for others")
        target_user = await db.users.find_one({"username": body.username, "is_active": True})
        if not target_user:
            raise HTTPException(status_code=404, detail="Target user not found")

    tenant_id = body.tenant_id or target_user.get("tenant_id")
    if not tenant_id:
        raise HTTPException(status_code=400, detail="User has no assigned tenant_id; specify tenant_id")

    if not await db.tool_profiles.find_one({"_id": body.profile_name}):
        raise HTTPException(status_code=400, detail=f"Profile '{body.profile_name}' not found")

    raw, token_hash, prefix = generate_mcp_token(tenant_id)
    now = datetime.now(timezone.utc)
    expires_at = now + timedelta(days=body.expires_days) if body.expires_days else None

    doc = {
        "name": body.name,
        "token_hash": token_hash,
        "token_prefix": prefix,
        "user_id": target_user["_id"],
        "tenant_id": tenant_id,
        "profile_name": body.profile_name,
        "expires_at": expires_at,
        "revoked_at": None,
        "last_used_at": None,
        "created_at": now,
    }
    res = await db.mcp_tokens.insert_one(doc)

    mcp_config = {
        "mcpServers": {
            "mcp-hub": {
                "type": "http",
                "url": settings.mcp_public_url,
                "headers": {"Authorization": f"Bearer {raw}"},
            }
        }
    }
    return {
        "id": str(res.inserted_id),
        "token": raw,  # Shown only once
        "token_prefix": prefix,
        "tenant_id": tenant_id,
        "profile_name": body.profile_name,
        "mcp_config": mcp_config,
    }


@router.post("/tokens/{token_id}/revoke")
async def revoke_token(token_id: str, current: dict = Depends(get_current_user)) -> dict[str, Any]:
    db = get_db()
    tok = await db.mcp_tokens.find_one({"_id": ObjectId(token_id)})
    if not tok:
        raise HTTPException(status_code=404, detail="Token not found")
    if current["role"] != "admin" and tok["user_id"] != current["_id"]:
        raise HTTPException(status_code=403, detail="Forbidden")

    await db.mcp_tokens.update_one(
        {"_id": ObjectId(token_id)},
        {"$set": {"revoked_at": datetime.now(timezone.utc)}},
    )
    return {"id": token_id, "revoked": True}


# ---------- Backends & Profiles ----------

class BackendCreate(BaseModel):
    name: str = Field(..., pattern=r"^[a-z0-9-]+$")
    url: str
    enabled: bool = True
    exposed_tools: list[str] = []
    bearer_token: str | None = None


class ProfileCreate(BaseModel):
    name: str = Field(..., pattern=r"^[a-z0-9-]+$")
    description: str = ""
    allowed_tools: list[str] = []


@router.get("/backends")
async def list_backends(_: dict = Depends(require_admin)) -> list[dict[str, Any]]:
    db = get_db()
    rows = []
    async for b in db.mcp_backends.find().sort("_id", 1):
        rows.append({
            "name": b["_id"],
            "url": b["url"],
            "enabled": b.get("enabled", True),
            "exposed_tools": b.get("exposed_tools", []),
            "has_auth": bool(b.get("auth_token_enc")),
        })
    return rows


@router.post("/backends", status_code=status.HTTP_201_CREATED)
async def upsert_backend(body: BackendCreate, _: dict = Depends(require_admin)) -> dict[str, Any]:
    db = get_db()
    update: dict[str, Any] = {
        "url": body.url.strip(),
        "enabled": body.enabled,
        "exposed_tools": body.exposed_tools,
        "updated_at": datetime.now(timezone.utc),
    }
    if body.bearer_token is not None:
        update["auth_token_enc"] = encrypt_secret(body.bearer_token) if body.bearer_token else None
    await db.mcp_backends.update_one({"_id": body.name}, {"$set": update}, upsert=True)
    return {"name": body.name, "status": "saved"}


@router.delete("/backends/{name}")
async def delete_backend(name: str, _: dict = Depends(require_admin)) -> dict[str, Any]:
    db = get_db()
    res = await db.mcp_backends.delete_one({"_id": name})
    if res.deleted_count == 0:
        raise HTTPException(status_code=404, detail="Backend not found")
    return {"name": name, "deleted": True}


@router.post("/backends/{name}/discover")
async def discover_backend_tools(name: str, _: dict = Depends(require_admin)) -> dict[str, Any]:
    import httpx
    db = get_db()
    backend = await db.mcp_backends.find_one({"_id": name})
    if not backend:
        raise HTTPException(status_code=404, detail="Backend not found")

    headers: dict[str, str] = {}
    tok = decrypt_secret(backend.get("auth_token_enc"))
    if tok:
        headers["Authorization"] = f"Bearer {tok}"

    async with httpx.AsyncClient(timeout=10.0) as client:
        r = await client.post(
            backend["url"],
            json={"jsonrpc": "2.0", "id": "discover", "method": "tools/list", "params": {}},
            headers=headers,
        )
        r.raise_for_status()
        tools = (r.json().get("result") or {}).get("tools", [])
        return {"name": name, "tools": tools}


@router.get("/profiles")
async def list_profiles(_: dict = Depends(get_current_user)) -> list[dict[str, Any]]:
    db = get_db()
    return [{"name": p["_id"], "description": p.get("description", ""), "allowed_tools": p.get("allowed_tools", [])} async for p in db.tool_profiles.find().sort("_id", 1)]


@router.post("/profiles", status_code=status.HTTP_201_CREATED)
async def upsert_profile(body: ProfileCreate, _: dict = Depends(require_admin)) -> dict[str, Any]:
    db = get_db()
    await db.tool_profiles.update_one(
        {"_id": body.name},
        {"$set": {"description": body.description, "allowed_tools": body.allowed_tools}, "$setOnInsert": {"created_at": datetime.now(timezone.utc)}},
        upsert=True,
    )
    return {"name": body.name, "status": "saved"}


# ---------- Audit Logs ----------

@router.get("/audit")
async def list_audit(
    tenant_id: str | None = None,
    session_id: str | None = None,
    username: str | None = None,
    limit: int = Query(default=50, le=500),
    current: dict = Depends(get_current_user),
) -> list[dict[str, Any]]:
    db = get_db()
    q: dict[str, Any] = {}
    if current["role"] != "admin":
        q["user_id"] = current["_id"]
    elif tenant_id:
        q["tenant_id"] = tenant_id
    if session_id:
        q["session_id"] = session_id
    if username:
        q["username"] = username

    rows = []
    async for a in db.audit_logs.find(q).sort("created_at", -1).limit(limit):
        a["id"] = str(a.pop("_id"))
        if a.get("user_id"):
            a["user_id"] = str(a["user_id"])
        rows.append(a)
    return rows
