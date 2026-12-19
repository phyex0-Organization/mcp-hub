from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from cryptography.fernet import Fernet
from fastapi import FastAPI
from motor.motor_asyncio import AsyncIOMotorClient
from pydantic import BaseModel
from pydantic_settings import BaseSettings, SettingsConfigDict

from app.code_indexer import build_tenant_code_index, sync_git_repo
from app.docs_etl import index_directory, index_document_file


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")
    mongo_uri: str = "mongodb://mcp_hub:changeme@localhost:27017/mcp_hub?authSource=admin"
    mongo_db: str = "mcp_hub"
    tenants_root: str = "/data/tenants"
    fileserver_root: str = "/data/fileserver"
    master_encryption_key: str = ""
    sync_interval_minutes: int = 15


settings = Settings()
_mongo: AsyncIOMotorClient | None = None
_scheduler = AsyncIOScheduler()


def _decrypt(stored: str | None) -> str | None:
    if not stored:
        return None
    if stored.startswith("plain:"):
        return stored[6:]
    if stored.startswith("enc:") and settings.master_encryption_key:
        return Fernet(settings.master_encryption_key.encode()).decrypt(stored[4:].encode()).decode()
    return stored


async def sync_tenant(tenant_id: str) -> dict[str, Any]:
    db = _mongo[settings.mongo_db]
    tenant = await db.tenants.find_one({"_id": tenant_id})
    if not tenant:
        return {"error": f"Tenant '{tenant_id}' not found"}

    tenants_root = Path(settings.tenants_root)
    git_token = _decrypt(tenant.get("git_cred_enc"))

    # 1. Sync Git repos
    for repo in tenant.get("git_sources", []):
        if not repo.get("enabled", True):
            continue
        url = repo["url"]
        name = repo.get("name") or url.rstrip("/").rsplit("/", 1)[-1].removesuffix(".git")
        branch = repo.get("branch", "main")
        try:
            sync_git_repo(tenants_root / tenant_id / "repos" / name, url, branch, git_token)
        except Exception as exc:
            await db.sync_jobs.insert_one({
                "tenant_id": tenant_id, "source_type": "git", "source_ref": url,
                "status": "failed", "message": str(exc), "started_at": datetime.now(timezone.utc),
            })

    # 2. Build code + JAR graph
    code_stats = build_tenant_code_index(tenants_root, tenant_id)

    # 3. Sync docs (File server + uploaded mcp-hub/<tenant>/.../documents)
    docs_indexed = 0
    for src in tenant.get("doc_sources", []):
        src_path = Path(src["path"])
        tech_tag = src.get("tag", "")
        docs_indexed += index_directory(tenants_root, tenant_id, src_path, tech_tag=tech_tag)

    upload_dir = Path(settings.fileserver_root) / "mcp-hub" / tenant_id
    if upload_dir.exists():
        docs_indexed += index_directory(tenants_root, tenant_id, upload_dir)

    await db.sync_jobs.insert_one({
        "tenant_id": tenant_id,
        "source_type": "all",
        "source_ref": tenant_id,
        "status": "success",
        "message": f"code={code_stats}, docs_updated={docs_indexed}",
        "started_at": datetime.now(timezone.utc),
        "finished_at": datetime.now(timezone.utc),
    })
    return {"tenant_id": tenant_id, "code": code_stats, "docs_updated": docs_indexed}


async def _scheduled_sync_all() -> None:
    db = _mongo[settings.mongo_db]
    async for t in db.tenants.find({}, {"_id": 1}):
        await sync_tenant(t["_id"])


@asynccontextmanager
async def lifespan(_: FastAPI):
    global _mongo
    _mongo = AsyncIOMotorClient(settings.mongo_uri)
    _scheduler.add_job(_scheduled_sync_all, "interval", minutes=settings.sync_interval_minutes)
    _scheduler.start()
    yield
    _scheduler.shutdown(wait=False)
    _mongo.close()


app = FastAPI(title="MCP Hub Indexer Worker", version="0.1.0", lifespan=lifespan)


class IndexDocRequest(BaseModel):
    file_path: str
    tech_tag: str = ""


@app.get("/health")
async def health() -> dict[str, str]:
    return {"status": "ok"}


@app.post("/jobs/sync-tenant/{tenant_id}")
async def trigger_sync(tenant_id: str) -> dict[str, Any]:
    return await sync_tenant(tenant_id)


@app.post("/jobs/index-doc/{tenant_id}")
async def index_single_doc(tenant_id: str, body: IndexDocRequest) -> dict[str, Any]:
    updated = index_document_file(Path(settings.tenants_root), tenant_id, Path(body.file_path), tech_tag=body.tech_tag)
    return {"tenant_id": tenant_id, "file_path": body.file_path, "updated": updated}
