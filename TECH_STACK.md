# MCP Hub — Teknoloji Stack'i ve Araç Envanteri

Bu doküman, kapalı ağda (air-gapped) çalışacak **MCP Hub** platformunun tüm katmanları için seçilen kesin teknoloji, kütüphane ve Docker base image kararlarını bir araya getirir.

---

## 1. Genel Stack Özeti

| Katman | Teknoloji / Kütüphane | Neden Seçildi? |
| :--- | :--- | :--- |
| **Container & Orkestrasyon** | Docker + Docker Compose (`linux/amd64`) | Dışarıda tek `.tar` olarak build edilip kapalı ağa taşınabilir |
| **Control Plane DB** | **PostgreSQL 16** (`SQLAlchemy 2.x` + `asyncpg` + `Alembic`) | Kullanıcı, ekip, token, session ve `JSONB` audit logları için tek sağlam DB |
| **Doküman Arama Motoru** | **SQLite 3 FTS5** (`bm25()`) | GPU gerektirmez, milisaniyede tam metin + başlık bazlı arama, tenant başına izole `.db` |
| **Kod / AST / Graf Motoru** | **Graphify** (`graphifyy[mcp]`, Tree-sitter + NetworkX) | 0 token lokal AST parse ve call-graph; kapalı ağda AI bağlantısı olmadan çalışır |
| **MCP Protokolü** | **FastMCP** (`Streamable HTTP`) | Claude Code ile doğrudan uyumlu, proxy/mount desteği güçlü |
| **API & Admin Backend** | **FastAPI** + **Pydantic v2** + `httpx` | Hızlı, tip güvenli, async proxy ve REST API |
| **Admin Web UI** | **React + Vite + TypeScript** *(veya hafif alternatif: Jinja2 + HTMX)* | Multi-stage Docker build ile tek statik bundle olarak `mcp-router`'dan servis edilir |

---

## 2. Servis Bazlı Detaylı Envanter

### 2.1. `mcp-router` (Gateway + Admin UI)
- **Base Image:** `python:3.12-slim` (UI için multi-stage `node:20-alpine` build aşaması)
- **Python Paketleri:**
  - `fastapi`, `uvicorn[standard]`, `fastmcp`, `httpx`, `pydantic-settings`, `pyyaml`
  - `sqlalchemy[asyncio]`, `asyncpg`, `alembic`
  - `passlib[argon2]` (Admin UI kullanıcı şifre hash'i)
  - `cryptography` (Fernet — ekip Git/Nexus servis token'larını DB'de şifreli saklamak için)
- **Sorumluluklar:**
  - `Authorization: Bearer <token>` doğrulama (`sha256` hash eşleşmesi)
  - `Mcp-Session-Id` takibi (aktif proje/working-set + tekrarlı okuma engelleme)
  - Profil bazlı tool allowlist (`backend-dev` vb.)
  - `audit_logs` yazımı
  - Admin UI + REST API (Default Admin, Ekip, Kullanıcı, Token üretme/iptal, Hazır `claude mcp add` çıktısı)

### 2.2. `mcp-code` (Kod & Bağımlılık Grafı MCP)
- **Base Image:** `python:3.12-slim` + `openjdk-21-jdk-headless` *(Not: `javap` yalnızca JDK'da bulunur, JRE yetmez)*
- **Python & AST Paketleri:**
  - `fastmcp`, `networkx`, `tree-sitter`
  - **Graphify** (`graphifyy[mcp]`) — yalnızca Pass 1 (deterministik AST + call graph)
  - Gömülü Tree-sitter dil gramerleri: Java, Kotlin, TypeScript, JavaScript, Python, SQL, YAML
- **Sorumluluklar:**
  - `/data/tenants/<team_id>/code/` altındaki `graph.json` ve kütüphane indekslerini **read-only** sorgulama
  - `search_symbol`, `get_symbol_api`, `query_code_graph`, `find_usages`

### 2.3. `mcp-docs` (AKD & Teknoloji Dokümanları MCP)
- **Base Image:** `python:3.12-slim`
- **Python Paketleri:**
  - `fastmcp`, `pydantic`
  - Standart `sqlite3` (FTS5 aktif)
- **Opsiyonel (Faz 2+ Vektör Arama İstenirse):**
  - `sentence-transformers` + `BAAI/bge-m3` (build aşamasında image'a gömülü, `HF_HUB_OFFLINE=1`)
- **Sorumluluklar:**
  - `/data/tenants/<team_id>/docs/docs.db` üzerinden **Aşamalı Keşif (Progressive Disclosure)**
  - `search_docs` (sadece başlık + snippet), `get_doc_section` (sadece seçilen bölüm), `search_tech_docs` (versiyon etiketli)

### 2.4. `indexer-worker` (Offline Ingestion & Sync)
- **Base Image:** `eclipse-temurin:21-jdk` + Python 3.12 + Node.js 20 LTS
- **CLI & Sistem Araçları (Image içinde gömülü):**
  - `git` (Bitbucket / GitLab / GitHub)
  - `maven` (`mvn`), `gradle` (Nexus / JFrog `settings.xml` ile)
  - `npm` (`--ignore-scripts` ile `.tgz` çekme)
  - **Vineflower** (`/opt/tools/vineflower.jar`) veya **CFR** (`/opt/tools/cfr.jar`) — `-sources.jar` olmayan binary JAR'lar için offline stub/decompile
- **Doküman Dönüştürme (ETL) Paketleri:**
  - **Hafif (Varsayılan, 0 ML modeli):** `markitdown`, `pymupdf` (`fitz`), `python-docx`
  - **Gelişmiş (Karmaşık tablo/PDF gerekirse):** `docling` (modeller build aşamasında image'a gömülü + `HF_HUB_OFFLINE=1`)
- **Zamanlama:** `apscheduler` (periyodik Git/Nexus/File Server sync) + iç HTTP tetikleyici (Admin UI "Şimdi İndeksle" ve Git webhook'ları için)

---

## 3. Geliştirici Makinesi (Client) Gereksinimleri

- **Claude Code CLI** (Streamable HTTP MCP desteği ile):
  ```bash
  claude mcp add --transport http team-brain http://mcp-router.ic-ag/mcp \
    --header "Authorization: Bearer mcp_..."
  ```
- Her proje kökünde `docs/CLAUDE.md.template` dosyasından uyarlanmış kısa bir `CLAUDE.md`.
- LLM backend: İç ağdaki **`glm-5.3-flash`** (vLLM / SGLang üzerinde **Prefix Caching** açık olması önerilir).

---

## 4. Kapalı Ağ Build & Taşıma Akışı

```bash
# 1. İnternet erişimli build makinesinde imajları oluştur:
docker compose -f deploy/docker-compose.example.yaml build

# 2. Tek tar arşivine kaydet (veya iç Harbor/Nexus registry'ye pushla):
docker save -o mcp-hub-images.tar \
  mcp-hub-mcp-router mcp-hub-mcp-code mcp-hub-mcp-docs mcp-hub-indexer-worker postgres:16-alpine

# 3. Kapalı ağdaki sunucuda yükle ve başlat:
docker load -i mcp-hub-images.tar
docker compose up -d
```
