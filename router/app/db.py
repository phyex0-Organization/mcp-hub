from motor.motor_asyncio import AsyncIOMotorClient, AsyncIOMotorDatabase
from app.config import settings

_client: AsyncIOMotorClient | None = None


def get_client() -> AsyncIOMotorClient:
    global _client
    if _client is None:
        _client = AsyncIOMotorClient(settings.mongo_uri)
    return _client


def get_db() -> AsyncIOMotorDatabase:
    return get_client()[settings.mongo_db]


async def ensure_indexes() -> None:
    db = get_db()
    await db.users.create_index("username", unique=True)
    await db.mcp_tokens.create_index("token_hash", unique=True)
    await db.mcp_tokens.create_index("user_id")
    await db.audit_logs.create_index([("tenant_id", 1), ("created_at", -1)])
    await db.audit_logs.create_index([("session_id", 1), ("created_at", 1)])
    await db.mcp_sessions.create_index("last_seen_at", expireAfterSeconds=86400)


async def close_db() -> None:
    global _client
    if _client is not None:
        _client.close()
        _client = None
