-- MCP Hub Control Plane & Audit Veritabanı Şeması (PostgreSQL 16)

CREATE EXTENSION IF NOT EXISTS "pgcrypto";

-- 1. Ekipler (Tenants) — Fiziksel izolasyon birimi
CREATE TABLE tenants (
    id              VARCHAR(64) PRIMARY KEY, -- örn: 'ekip-odeme'
    display_name    VARCHAR(128) NOT NULL,
    isolation_mode  VARCHAR(16) NOT NULL DEFAULT 'physical', -- 'physical' | 'logical'
    git_cred_enc    TEXT,                    -- Fernet ile şifrelenmiş ekip Git servis token'ı
    nexus_cred_enc  TEXT,                    -- Fernet ile şifrelenmiş ekip Nexus/JFrog token'ı
    config_json     JSONB NOT NULL DEFAULT '{}'::jsonb, -- git_sources, package_registries, doc_sources
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. Kullanıcılar (Default admin + geliştiriciler)
CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    username        VARCHAR(64) UNIQUE NOT NULL,
    password_hash   TEXT NOT NULL,           -- Admin UI girişi için Argon2 hash
    role            VARCHAR(16) NOT NULL DEFAULT 'developer', -- 'admin' | 'developer'
    tenant_id       VARCHAR(64) REFERENCES tenants(id) ON DELETE SET NULL,
    is_active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 3. Tool Profilleri (glm-5.3-flash için context koruyan allowlist profilleri)
CREATE TABLE tool_profiles (
    name            VARCHAR(64) PRIMARY KEY, -- örn: 'backend-dev'
    description     TEXT,
    allowed_tools   JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 4. Arka Plan MCP Sunucuları (Dinamik router hedefleri)
CREATE TABLE mcp_backends (
    name            VARCHAR(64) PRIMARY KEY, -- örn: 'mcp-code', 'mcp-docs'
    url             TEXT NOT NULL,           -- örn: 'http://mcp-code:8001/mcp'
    enabled         BOOLEAN NOT NULL DEFAULT TRUE,
    exposed_tools   JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 5. Agent (Claude Code) MCP Bearer Token'ları
CREATE TABLE mcp_tokens (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name            VARCHAR(128) NOT NULL,   -- örn: 'halit-macbook-claude'
    token_hash      CHAR(64) UNIQUE NOT NULL,-- SHA-256 hex digest
    token_prefix    VARCHAR(16) NOT NULL,    -- Ekranda tanımak için ilk karakterler (mcp_ekip_...)
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    tenant_id       VARCHAR(64) NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    profile_name    VARCHAR(64) NOT NULL REFERENCES tool_profiles(name),
    expires_at      TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ,
    last_used_at    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 6. Aktif MCP Oturumları (Working-set & Tekrarlı okuma önleme)
CREATE TABLE mcp_sessions (
    session_id      VARCHAR(128) PRIMARY KEY,
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    tenant_id       VARCHAR(64) NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    active_project  VARCHAR(128),
    working_set     JSONB NOT NULL DEFAULT '{}'::jsonb, -- görülen sembol/doküman cache özeti
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seen_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 7. Merkezi Audit Logları
CREATE TABLE audit_logs (
    id              BIGSERIAL PRIMARY KEY,
    session_id      VARCHAR(128),
    user_id         UUID REFERENCES users(id) ON DELETE SET NULL,
    tenant_id       VARCHAR(64),
    backend_name    VARCHAR(64),
    tool_name       VARCHAR(128) NOT NULL,
    arguments       JSONB NOT NULL DEFAULT '{}'::jsonb,
    duration_ms     INTEGER NOT NULL,
    response_chars  INTEGER NOT NULL DEFAULT 0,
    status          VARCHAR(16) NOT NULL,    -- 'ok' | 'error' | 'denied' | 'dedup'
    error_message   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_tenant_time ON audit_logs (tenant_id, created_at DESC);
CREATE INDEX idx_audit_session ON audit_logs (session_id, created_at ASC);

-- 8. İndeksleme (Sync) İş Geçmişi
CREATE TABLE sync_jobs (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    source_type     VARCHAR(32) NOT NULL,    -- 'git' | 'maven' | 'npm' | 'docs'
    source_ref      TEXT NOT NULL,
    status          VARCHAR(16) NOT NULL,    -- 'queued' | 'running' | 'success' | 'failed'
    last_hash       VARCHAR(128),
    message         TEXT,
    started_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at     TIMESTAMPTZ
);
