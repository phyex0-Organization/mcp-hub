# MCP Hub — Teknoloji Stack'i ve Araç Envanteri

Bu doküman, internet bağlantısı olmadan (offline) veya hibrit ortamlarda çalışabilen **MCP Hub** platformunun tüm katmanları için seçilen teknoloji, kütüphane ve Docker base image kararlarını bir araya getirir.

---

## 1. Genel Stack Özeti

| Katman | Teknoloji / Kütüphane | Neden Seçildi? |
| :--- | :--- | :--- |
| **Container & Orkestrasyon** | Docker + Docker Compose (`linux/amd64`) | Tek `.tar` veya registry üzerinden internet olmadan da kolayca taşınıp çalıştırılabilir |
| **Control Plane DB** | **MongoDB 8** (`Spring Data MongoDB`) | Kullanıcı, ekip, LLM env, MCP token, session ve audit logları için esnek belge yapısı |
| **Router + Admin + Worker** | **Java 21+ / Spring Boot 4.x.x** (`Spring Web`, `Spring Security`, `RestClient`/`WebClient`) | Kurum içi ana geliştirme stack'i; JAR/Maven/Nexus çözümlemesi JVM içinde doğal çalışır |
| **JAR & Maven Çözümleme** | **ClassGraph + ASM + JavaParser + Eclipse Aether** | Subprocess açmadan `.jar`/`.class` imzalarını okur ve Graphify'ı tetikler |
| **Doküman ETL (Worker)** | **Apache PDFBox + Apache POI** | Saf Java PDF/Word → Markdown dönüşümü (0 ML modeli, hafif image) |
| **Kod / AST MCP (`mcp-code`)** | **Python + Graphify** (Reuse konteyner) | Hazır Tree-sitter + NetworkX `graph.json` motoru; Docker konteyneri olarak reuse edilir |
| **Doküman MCP (`mcp-docs`)** | **Python + SQLite 3 FTS5 (`bm25()`)** (Reuse konteyner) | GPU gerektirmez, milisaniyede bölüm bazlı arama; Docker konteyneri olarak reuse edilir |
| **Admin Web UI** | **Embedded HTML + CSS + Vanilla JS (ES Modules)** | Sıfır Node/npm build maliyeti, sıfır CDN bağımlılığı; `resources/static/` altından doğrudan servis edilir |

---

## 2. Servis Bazlı Detaylı Envanter

### 2.1. `mcp-router` (Spring Boot 4.x.x — Gateway + Admin UI + Session + Audit)
- **Base Image:** `eclipse-temurin:21-jre-jammy` (build: `maven:3.9-eclipse-temurin-21`)
- **UI:** `src/main/resources/static/` altında embedded HTML/CSS/JS (dış CDN veya ayrı frontend build gerektirmez)
- **Bağımlılıklar:**
  - `spring-boot-starter-web` (veya `webflux`), `spring-boot-starter-security`, `spring-boot-starter-data-mongodb`, `spring-boot-starter-validation`
  - `jackson-dataformat-yaml` (`bootstrap.yaml` yükleme)
  - `jjwt` / Spring Security Crypto (Admin JWT + MCP Bearer `sha256` + AES-GCM/Fernet şifreleme)
- **Sorumluluklar:**
  - `Authorization: Bearer <token>` doğrulama (`sha256` hash eşleşmesi)
  - `Mcp-Session-Id` takibi (aktif proje/working-set + tekrarlı okuma engelleme)
  - Profil bazlı tool allowlist (`backend-dev` vb.) ve harici/Dockerize MCP backend ekleme
  - MongoDB 8 `audit_logs` yazımı
  - Admin UI + REST API (Default Admin, Ekip, Kullanıcı, LLM Env, Token üretme/iptal, Hazır MCP bağlantı ayarı)

### 2.2. `mcp-code` (Kod & Bağımlılık Grafı MCP)
- **Base Image:** `python:3.12-slim` + `openjdk-21-jdk-headless` *(Not: `javap` yalnızca JDK'da bulunur, JRE yetmez)*
- **Python & AST Paketleri:**
  - `fastmcp`, `networkx`, `tree-sitter`
  - **Graphify** (`graphifyy[mcp]`) — yalnızca Pass 1 (deterministik AST + call graph)
  - Gömülü Tree-sitter dil gramerleri: Java, Kotlin, TypeScript, JavaScript, Python, SQL, YAML
- **Sorumluluklar:**
  - `/data/tenants/<team_id>/code/` altındaki `graph.json` ve kütüphane indekslerini **read-only** sorgulama
  - `search_symbol`, `get_symbol_api`, `query_code_graph`, `find_usages`

### 2.3. `mcp-docs` (Analiz & Teknoloji Dokümanları MCP)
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

- **MCP Uyumlu Herhangi Bir IDE veya CLI Aracı** (Streamable HTTP MCP desteği ile):
  ```json
  {
    "mcpServers": {
      "mcp-hub": {
        "type": "http",
        "url": "http://mcp-router.ic-ag/mcp",
        "headers": {
          "Authorization": "Bearer mcp_..."
        }
      }
    }
  }
  ```
- Her proje kökünde `docs/AGENT_RULES.md.template` dosyasından uyarlanmış kısa bir kural dosyası (`AGENTS.md`, `CLAUDE.md`, `.cursorrules` vb.).
- LLM backend: Lokal (vLLM / SGLang / Ollama — **Prefix Caching** açık olması önerilir) veya harici herhangi bir model.

---

## 4. Offline Build & Taşıma Akışı

```bash
# 1. İnternet erişimli build makinesinde imajları oluştur:
docker compose -f deploy/docker-compose.example.yaml build

# 2. Tek tar arşivine kaydet (veya iç Harbor/Nexus registry'ye pushla):
docker save -o mcp-hub-images.tar \
  mcp-hub-mcp-router mcp-hub-mcp-code mcp-hub-mcp-docs mcp-hub-indexer-worker mongo:8

# 3. Hedef sunucuda (internet olmadan da) yükle ve başlat:
docker load -i mcp-hub-images.tar
docker compose up -d
```
