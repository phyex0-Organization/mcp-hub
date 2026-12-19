# MongoDB Koleksiyon Tasarımı (Control Plane, LLM Env & Audit)

`mcp-router` veritabanı olarak **MongoDB 7** (`motor` async driver + `Beanie` veya `PyMongo` / Pydantic v2) kullanır.

## Koleksiyonlar ve İndeksler

### 1. `tenants` (Ekipler — Fiziksel İzolasyon)
```json
{
  "_id": "ekip-odeme",
  "display_name": "Ödeme Sistemleri Ekibi",
  "isolation_mode": "physical",
  "git_cred_enc": "<fernet_encrypted>",
  "nexus_cred_enc": "<fernet_encrypted>",
  "git_sources": [{ "provider": "bitbucket", "url": "...", "branch": "main" }],
  "package_registries": [{ "type": "maven", "provider": "nexus", "url": "...", "include_groups": ["com.sirket.odeme"] }],
  "doc_sources": [{ "type": "fileserver", "path": "/mnt/akd/ekip-odeme" }],
  "created_at": "ISODate",
  "updated_at": "ISODate"
}
```

### 2. `users` (Default Admin + Geliştiriciler + LLM Env Ayarları)
```json
{
  "_id": "ObjectId",
  "username": "halit",
  "password_hash": "<argon2_hash>",
  "role": "admin | developer",
  "tenant_id": "ekip-odeme",
  "is_active": true,
  "llm_env": {
    "provider": "glm-local",
    "base_url": "http://llm-gateway.ic-ag/v1",
    "model": "glm-5.3-flash",
    "api_key_enc": "<fernet_encrypted_optional>",
    "extra_env": {
      "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1"
    }
  },
  "created_at": "ISODate"
}
```
- **İndeks:** `{ "username": 1 }` (`unique: true`)

### 3. `mcp_tokens` (Agent Bearer Token'ları)
```json
{
  "_id": "ObjectId",
  "name": "halit-macbook-claude",
  "token_hash": "<sha256_hex>",
  "token_prefix": "mcp_ekip_9f2a",
  "user_id": "ObjectId",
  "tenant_id": "ekip-odeme",
  "profile_name": "backend-dev",
  "expires_at": "ISODate | null",
  "revoked_at": "ISODate | null",
  "last_used_at": "ISODate | null",
  "created_at": "ISODate"
}
```
- **İndeksler:** `{ "token_hash": 1 }` (`unique: true`), `{ "user_id": 1 }`

### 4. `mcp_backends` & `tool_profiles`
- `mcp_backends`: `{ "_id": "mcp-code", "url": "http://mcp-code:8001/mcp", "enabled": true, "exposed_tools": [...] }`
- `tool_profiles`: `{ "_id": "backend-dev", "description": "...", "allowed_tools": [...] }`

### 5. `mcp_sessions` (Working-Set & Dedup)
```json
{
  "_id": "<Mcp-Session-Id>",
  "user_id": "ObjectId",
  "tenant_id": "ekip-odeme",
  "active_project": "odeme-api",
  "working_set": { "seen_symbols": [], "seen_doc_sections": [] },
  "created_at": "ISODate",
  "last_seen_at": "ISODate"
}
```
- **TTL İndeksi (opsiyonel):** `{ "last_seen_at": 1 }` (`expireAfterSeconds: 86400`)

### 6. `audit_logs` (Merkezi Denetim Kayıtları)
```json
{
  "_id": "ObjectId",
  "session_id": "<Mcp-Session-Id>",
  "user_id": "ObjectId",
  "username": "halit",
  "tenant_id": "ekip-odeme",
  "backend_name": "mcp-code",
  "tool_name": "get_symbol_api",
  "arguments": { "fqcn": "com.sirket.auth.TokenValidator" },
  "duration_ms": 42,
  "response_chars": 1240,
  "status": "ok | error | denied | dedup",
  "error_message": null,
  "created_at": "ISODate"
}
```
- **İndeksler:** `{ "tenant_id": 1, "created_at": -1 }`, `{ "session_id": 1, "created_at": 1 }`

### 7. `sync_jobs` (İndeksleme Geçmişi)
- `{ "_id": "ObjectId", "tenant_id": "...", "source_type": "git|maven|npm|docs", "source_ref": "...", "status": "...", "last_hash": "...", "started_at": "ISODate", "finished_at": "ISODate" }`
