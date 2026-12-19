from typing import Any

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel

from app.db import get_db
from app.deps import get_current_user
from app.security import create_jwt, decrypt_secret, verify_password

router = APIRouter(prefix="/api/auth", tags=["auth"])


class LoginRequest(BaseModel):
    username: str
    password: str


@router.post("/login")
async def login(body: LoginRequest) -> dict[str, Any]:
    db = get_db()
    user = await db.users.find_one({"username": body.username, "is_active": True})
    if not user or not verify_password(body.password, user["password_hash"]):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid credentials")

    token = create_jwt({"sub": str(user["_id"]), "username": user["username"], "role": user["role"]})
    return {
        "access_token": token,
        "token_type": "bearer",
        "user": {
            "username": user["username"],
            "role": user["role"],
            "tenant_id": user.get("tenant_id"),
        },
    }


@router.get("/me")
async def me(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
    llm_env = dict(user.get("llm_env") or {})
    if "api_key_enc" in llm_env:
        llm_env["has_api_key"] = bool(llm_env.pop("api_key_enc"))
    return {
        "id": str(user["_id"]),
        "username": user["username"],
        "role": user["role"],
        "tenant_id": user.get("tenant_id"),
        "llm_env": llm_env,
    }


@router.get("/me/claude-setup")
async def my_claude_setup(user: dict[str, Any] = Depends(get_current_user)) -> dict[str, Any]:
    """Return user's LLM env exports (with decrypted key for their own terminal)."""
    llm_env = dict(user.get("llm_env") or {})
    exports: dict[str, str] = {}
    if llm_env.get("base_url"):
        exports["ANTHROPIC_BASE_URL"] = llm_env["base_url"]
    if llm_env.get("model"):
        exports["ANTHROPIC_MODEL"] = llm_env["model"]
    api_key = decrypt_secret(llm_env.get("api_key_enc"))
    if api_key:
        exports["ANTHROPIC_AUTH_TOKEN"] = api_key
    for k, v in (llm_env.get("extra_env") or {}).items():
        exports[str(k)] = str(v)

    shell_lines = [f'export {k}="{v}"' for k, v in exports.items()]
    return {"exports": exports, "shell_snippet": "\n".join(shell_lines)}
