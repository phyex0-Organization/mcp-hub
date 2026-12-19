from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx
from fastapi import APIRouter, Depends, File, Form, HTTPException, UploadFile
from pydantic import BaseModel

from app.config import settings
from app.db import get_db
from app.deps import get_current_user
from app.security import decrypt_secret

router = APIRouter(prefix="/api", tags=["sources"])

ALLOWED_DOC_EXTS = {".pdf", ".docx", ".md", ".markdown", ".txt"}


class DiscoverRequest(BaseModel):
    provider: str = "github"  # github | gitlab | bitbucket
    api_base: str = "https://api.github.com"  # e.g. https://gitlab.ic-ag/api/v4 or https://bitbucket.ic-ag/rest/api/1.0
    org_or_project: str | None = None


class SelectReposRequest(BaseModel):
    repos: list[dict[str, Any]]  # [{"name": "...", "url": "...", "branch": "main", "provider": "..."}]


@router.post("/tenants/{tenant_id}/discover-repos")
async def discover_git_repos(
    tenant_id: str,
    body: DiscoverRequest,
    current: dict = Depends(get_current_user),
) -> list[dict[str, Any]]:
    if current["role"] != "admin" and current.get("tenant_id") != tenant_id:
        raise HTTPException(status_code=403, detail="Forbidden")

    db = get_db()
    tenant = await db.tenants.find_one({"_id": tenant_id})
    if not tenant:
        raise HTTPException(status_code=404, detail="Tenant not found")

    token = decrypt_secret(tenant.get("git_cred_enc"))
    headers: dict[str, str] = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"

    base = body.api_base.rstrip("/")
    async with httpx.AsyncClient(timeout=15.0) as client:
        if body.provider == "github":
            url = f"{base}/orgs/{body.org_or_project}/repos?per_page=100" if body.org_or_project else f"{base}/user/repos?per_page=100"
            r = await client.get(url, headers=headers)
            r.raise_for_status()
            return [
                {"name": item["name"], "url": item["clone_url"], "branch": item.get("default_branch", "main"), "provider": "github"}
                for item in r.json()
            ]
        if body.provider == "gitlab":
            url = f"{base}/projects?membership=true&per_page=100"
            if body.org_or_project:
                url = f"{base}/groups/{body.org_or_project}/projects?per_page=100"
            r = await client.get(url, headers={"PRIVATE-TOKEN": token or ""})
            r.raise_for_status()
            return [
                {"name": item["path"], "url": item["http_url_to_repo"], "branch": item.get("default_branch", "main"), "provider": "gitlab"}
                for item in r.json()
            ]
        if body.provider == "bitbucket":
            proj = body.org_or_project or ""
            url = f"{base}/projects/{proj}/repos?limit=100" if proj else f"{base}/repos?limit=100"
            r = await client.get(url, headers=headers)
            r.raise_for_status()
            values = r.json().get("values", [])
            out = []
            for item in values:
                clones = item.get("links", {}).get("clone", [])
                http_url = next((c["href"] for c in clones if c.get("name") == "http"), "")
                out.append({"name": item["slug"], "url": http_url, "branch": "main", "provider": "bitbucket"})
            return out

    raise HTTPException(status_code=400, detail=f"Unsupported provider: {body.provider}")


@router.post("/tenants/{tenant_id}/select-repos")
async def select_repos(
    tenant_id: str,
    body: SelectReposRequest,
    current: dict = Depends(get_current_user),
) -> dict[str, Any]:
    if current["role"] != "admin" and current.get("tenant_id") != tenant_id:
        raise HTTPException(status_code=403, detail="Forbidden")
    db = get_db()
    await db.tenants.update_one(
        {"_id": tenant_id},
        {"$set": {"git_sources": body.repos, "updated_at": datetime.now(timezone.utc)}},
    )
    return {"tenant_id": tenant_id, "selected_count": len(body.repos)}


@router.post("/tenants/{tenant_id}/sync")
async def trigger_tenant_sync(tenant_id: str, current: dict = Depends(get_current_user)) -> dict[str, Any]:
    if current["role"] != "admin" and current.get("tenant_id") != tenant_id:
        raise HTTPException(status_code=403, detail="Forbidden")
    async with httpx.AsyncClient(timeout=120.0) as client:
        r = await client.post(f"{settings.indexer_worker_url}/jobs/sync-tenant/{tenant_id}")
        r.raise_for_status()
        return r.json()


@router.post("/docs/upload")
async def upload_document(
    file: UploadFile = File(...),
    tenant_id: str | None = Form(default=None),
    tech_tag: str = Form(default=""),
    current: dict = Depends(get_current_user),
) -> dict[str, Any]:
    target_tenant = tenant_id or current.get("tenant_id")
    if not target_tenant:
        raise HTTPException(status_code=400, detail="tenant_id is required")
    if current["role"] != "admin" and current.get("tenant_id") != target_tenant:
        raise HTTPException(status_code=403, detail="Forbidden")

    filename = Path(file.filename or "document.md").name
    if Path(filename).suffix.lower() not in ALLOWED_DOC_EXTS:
        raise HTTPException(status_code=400, detail=f"Unsupported file type: {filename}")

    # Store under <fileserver_root>/mcp-hub/<tenant>/<username>/documents/<filename>
    dest_dir = Path(settings.fileserver_root) / "mcp-hub" / target_tenant / current["username"] / "documents"
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest_path = dest_dir / filename
    dest_path.write_bytes(await file.read())

    db = get_db()
    await db.uploaded_docs.insert_one({
        "tenant_id": target_tenant,
        "username": current["username"],
        "filename": filename,
        "path": str(dest_path),
        "tech_tag": tech_tag,
        "uploaded_at": datetime.now(timezone.utc),
    })

    # Trigger immediate indexing via indexer-worker
    indexed = False
    try:
        async with httpx.AsyncClient(timeout=30.0) as client:
            r = await client.post(
                f"{settings.indexer_worker_url}/jobs/index-doc/{target_tenant}",
                json={"file_path": str(dest_path), "tech_tag": tech_tag},
            )
            if r.status_code == 200:
                indexed = bool(r.json().get("updated"))
    except Exception:
        pass

    return {"path": str(dest_path), "tenant_id": target_tenant, "indexed": indexed}
