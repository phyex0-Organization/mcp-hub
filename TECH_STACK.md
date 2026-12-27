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

### 2.4. `indexer-worker` (Spring Boot 4.x.x — All-in-One Offline Ingestion & Sync)
- **Base Image:** `eclipse-temurin:21-jre-jammy` (build: `maven:3.9-eclipse-temurin-21`)
- **Maven (`pom.xml`) Dependency Ağacı (Harici CLI gerektirmez):**
  - **Git (JGit):** `org.eclipse.jgit:org.eclipse.jgit` (`lsRemote`, `clone`, `fetch`, `pull`, commit SHA takibi)
  - **Git Sağlayıcı Keşfi:** Spring `RestClient` (Bitbucket / GitLab / GitHub REST API)
  - **Nexus / JFrog Resolver:** `org.apache.maven.resolver` (Eclipse Aether — `.jar` ve `-sources.jar` indirme)
  - **JAR & Kod Analizi:** `io.github.classgraph:classgraph` + `com.github.javaparser:javaparser-core` (JVM içi imza & AST analizi)
  - **Doküman ETL (PDF/Word/MD):** `org.apache.pdfbox:pdfbox` + `org.apache.poi:poi-ooxml` (0 ML modeli, saf Java)
  - **Veritabanı & Zamanlama:** `spring-boot-starter-data-mongodb` + Spring `@Scheduled` (ve GW'den gelen HTTP tetiklemeleri)
- **Çıktılar:**
  - Dokümanlar → temiz `.md` + SQLite FTS5 (`docs.db`)
  - `.md` içindeki sınıf/endpoint/tablo referansları → `graph.json` içinde `DOCUMENTED_IN` / `MENTIONS` bağları
  - Kod + JAR/NPM → **Graphify** (`graph.json`) + `libs_index.json` (`USES_LIB_SYMBOL` çapraz bağları)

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
