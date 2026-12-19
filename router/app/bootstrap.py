from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import yaml

from app.config import settings
from app.db import get_db
from app.security import hash_password


async def run_bootstrap() -> None:
    """Seed default admin and optional bootstrap.yaml into MongoDB idempotently."""
    db = get_db()
    now = datetime.now(timezone.utc)

    # 1. Default admin user
    await db.users.update_one(
        {"username": settings.bootstrap_admin_user},
        {
            "$setOnInsert": {
                "username": settings.bootstrap_admin_user,
                "password_hash": hash_password(settings.bootstrap_admin_password),
                "role": "admin",
                "tenant_id": None,
                "is_active": True,
                "llm_env": {},
                "created_at": now,
            }
        },
        upsert=True,
    )

    cfg_path = Path(settings.bootstrap_config)
    if not cfg_path.exists():
        return

    data: dict[str, Any] = yaml.safe_load(cfg_path.read_text(encoding="utf-8")) or {}

    # 2. Backends
    for b in data.get("backends", []):
        await db.mcp_backends.update_one(
            {"_id": b["name"]},
            {
                "$setOnInsert": {
                    "_id": b["name"],
                    "url": b["url"],
                    "enabled": b.get("enabled", True),
                    "exposed_tools": b.get("exposed_tools", []),
                    "updated_at": now,
                }
            },
            upsert=True,
        )

    # 3. Tool profiles
    for name, p in data.get("profiles", {}).items():
        await db.tool_profiles.update_one(
            {"_id": name},
            {
                "$setOnInsert": {
                    "_id": name,
                    "description": p.get("description", ""),
                    "allowed_tools": p.get("tools", []),
                    "created_at": now,
                }
            },
            upsert=True,
        )

    # 4. Tenants
    for t in data.get("tenants", []):
        await db.tenants.update_one(
            {"_id": t["id"]},
            {
                "$setOnInsert": {
                    "_id": t["id"],
                    "display_name": t.get("display_name", t["id"]),
                    "isolation_mode": t.get("isolation_mode", "physical"),
                    "git_sources": t.get("git_sources", []),
                    "package_registries": t.get("package_registries", []),
                    "doc_sources": t.get("doc_sources", []),
                    "created_at": now,
                    "updated_at": now,
                }
            },
            upsert=True,
        )
