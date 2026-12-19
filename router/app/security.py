import hashlib
import secrets
from datetime import datetime, timedelta, timezone
from typing import Any

import jwt
from argon2 import PasswordHasher
from argon2.exceptions import VerifyMismatchError
from cryptography.fernet import Fernet, InvalidToken

from app.config import settings

_ph = PasswordHasher()


def hash_password(password: str) -> str:
    return _ph.hash(password)


def verify_password(password: str, password_hash: str) -> bool:
    try:
        return _ph.verify(password_hash, password)
    except VerifyMismatchError:
        return False


def _get_fernet() -> Fernet | None:
    if not settings.master_encryption_key:
        return None
    return Fernet(settings.master_encryption_key.encode("utf-8"))


def encrypt_secret(value: str | None) -> str | None:
    if not value:
        return None
    f = _get_fernet()
    if f is None:
        # Dev fallback: mark clearly when MASTER_ENCRYPTION_KEY is unset
        return f"plain:{value}"
    return f"enc:{f.encrypt(value.encode('utf-8')).decode('utf-8')}"


def decrypt_secret(stored: str | None) -> str | None:
    if not stored:
        return None
    if stored.startswith("plain:"):
        return stored[6:]
    if stored.startswith("enc:"):
        f = _get_fernet()
        if f is None:
            return None
        try:
            return f.decrypt(stored[4:].encode("utf-8")).decode("utf-8")
        except InvalidToken:
            return None
    return stored


def generate_mcp_token(tenant_id: str) -> tuple[str, str, str]:
    """Return (raw_token, sha256_hash, display_prefix)."""
    slug = "".join(c for c in tenant_id if c.isalnum())[:8] or "hub"
    raw = f"mcp_{slug}_{secrets.token_urlsafe(24)}"
    token_hash = hashlib.sha256(raw.encode("utf-8")).hexdigest()
    prefix = raw[:16]
    return raw, token_hash, prefix


def hash_mcp_token(raw_token: str) -> str:
    return hashlib.sha256(raw_token.encode("utf-8")).hexdigest()


def create_jwt(payload: dict[str, Any]) -> str:
    now = datetime.now(timezone.utc)
    data = {
        **payload,
        "iat": now,
        "exp": now + timedelta(hours=settings.jwt_expire_hours),
    }
    return jwt.encode(data, settings.jwt_secret, algorithm="HS256")


def decode_jwt(token: str) -> dict[str, Any]:
    return jwt.decode(token, settings.jwt_secret, algorithms=["HS256"])
