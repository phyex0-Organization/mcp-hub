# MongoDB 8 Koleksiyon Tasarımı (Control Plane, Credentials, API Keys & Audit)

`mcp-router` ve `indexer-worker` ortak **MongoDB 8** veritabanını kullanır.

## Koleksiyonlar ve İndeksler

### 1. `users` (Admin + Kullanıcılar + Kişisel Credentials & Kaynaklar)
```json
{
  "_id": "ObjectId",
  "username": "halit",
  "password_hash": "<argon2_or_bcrypt_hash>",
  "role": "admin | user",
  "workspace_id": "halit",
  "is_active": true,
  "connections": {
    "git": [
      {
        "id": "bitbucket-work",
        "provider": "bitbucket | github | gitlab",
        "base_url": "https://git.ic-ag",
        "username": "halit.yesildal",
        "secret_enc": "<encrypted_pat_or_password>"
      }
    ],
    "registries": [
      {
        "id": "nexus-corp",
        "provider": "nexus | jfrog",
        "type": "maven | npm",
        "url": "https://nexus.ic-ag/repository/maven-group/",
        "username": "halit.yesildal",
        "secret_enc": "<encrypted_token_or_password>"
      }
    ]
  },
  "sources": {
    "git_repos": [
      {
        "connection_id": "bitbucket-work",
        "repo_name": "odeme-api",
        "clone_url": "https://git.ic-ag/scm/odeme/odeme-api.git",
        "available_branches": ["main", "develop"],
        "indexed_branch": "main",
        "enabled": true,
        "last_indexed_commit": "a1b2c3d4",
        "last_indexed_at": "ISODate"
      }
    ],
    "doc_dirs": ["/mnt/fileserver/mcp-hub/halit/documents"],
    "tech_docs": [{ "tag": "spring-boot:4.0", "path": "/mnt/tech-docs/spring-boot-4" }]
  },
  "llm_env": {
    "provider": "openai-compatible",
    "base_url": "http://llm-gateway.ic-ag/v1",
    "model": "<model-adi>",
    "api_key_enc": "<encrypted_optional>",
    "extra_env": {}
  },
  "created_at": "ISODate",
  "updated_at": "ISODate"
}
```
- **İndeks:** `{ "username": 1 }` (`unique: true`)

### 2. `mcp_tokens` (Kullanıcıların Ürettiği MCP API Key'ler)
```json
{
  "_id": "ObjectId",
  "name": "halit-laptop-ide",
  "token_hash": "<sha256_hex>",
  "token_prefix": "mcp_halit_9f2a",
  "user_id": "ObjectId",
  "workspace_id": "halit",
  "profile_name": "backend-dev",
  "expires_at": "ISODate | null",
  "revoked_at": "ISODate | null",
  "last_used_at": "ISODate | null",
  "created_at": "ISODate"
}
```
- **İndeksler:** `{ "token_hash": 1 }` (`unique: true`), `{ "user_id": 1 }`

### 3. `mcp_backends` & `tool_profiles` (Yalnızca Admin Yönetir)
- `mcp_backends`: `{ "_id": "mcp-code", "url": "http://mcp-code:8001/mcp", "source": "compose | ui", "enabled": true, "exposed_tools": [...], "auth_token_enc": null, "updated_at": "ISODate" }`
- `tool_profiles`: `{ "_id": "backend-dev", "description": "...", "allowed_tools": [...], "updated_at": "ISODate" }`

### 4. `mcp_sessions` (Working-Set & Dedup)
```json
{
  "_id": "<Mcp-Session-Id>",
  "user_id": "ObjectId",
  "workspace_id": "halit",
  "active_project": "odeme-api",
  "working_set": { "seen_keys": [] },
  "created_at": "ISODate",
  "last_seen_at": "ISODate"
}
```
- **TTL İndeksi:** `{ "last_seen_at": 1 }` (`expireAfterSeconds: 86400`)

### 5. `audit_logs` (Merkezi Denetim Kayıtları)
```json
{
  "_id": "ObjectId",
  "session_id": "<Mcp-Session-Id>",
  "user_id": "ObjectId",
  "username": "halit",
  "workspace_id": "halit",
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
- **İndeksler:** `{ "workspace_id": 1, "created_at": -1 }`, `{ "session_id": 1, "created_at": 1 }`

### 6. `sync_jobs` (GW ↔ Indexer Ortak İş Kuyruğu ve Geçmişi)
```json
{
  "_id": "ObjectId",
  "user_id": "ObjectId",
  "workspace_id": "halit",
  "source_type": "git | maven | npm | docs | all",
  "source_ref": "odeme-api",
  "status": "queued | running | success | failed",
  "last_hash": "...",
  "message": "...",
  "started_at": "ISODate",
  "finished_at": "ISODate"
}
```
- **İndeks:** `{ "workspace_id": 1, "started_at": -1 }`
