# MCP Hub — Mimari Tasarım Dokümanı

## 1. Problem Tanımı ve Kısıtlar

- **Ortam Esnekliği (Offline-First & Hibrit):** İnternet bağlantısı olmadan da lokal modellerle ya da standart ağlarda harici LLM'lerle kolayca çalışır.
- **Model & Araç Bağımsız Verimlilik:** Özellikle context penceresi veya token/sn hızı sınırlı modellerde gereksiz dosya taramayı önleyerek her MCP uyumlu araçta (IDE veya CLI agent'ları) yüksek hız ve tutarlılık sağlar.
- **Çok Rollü & Kullanıcı/Grup Odaklı Yapı:** Admin sistemi ve MCP'leri yönetirken; her kullanıcı kendi Git, Nexus/JFrog ve doküman kaynaklarını, kendi MCP API Key'lerini ve opsiyonel LLM ayarlarını yönetebilir.
- **Tekrarlı Okuma & JAR Maliyeti:** Agent her görevde dosyaları baştan sona okumak veya iç Nexus/JFrog JAR'larını açmak yerine tek çağrıda yapısal özet ve imza alır.
- **Model Cutoff Problemi:** Sabit ağırlıklı modeller güncel framework (örn. Spring Boot 4.x) API'lerini veya kurum içi kütüphaneleri doküman + JAR indeksinden doğrular.

---

## 2. Yüksek Seviyeli Mimari

Sistem **4 ana Docker servisi** ve **MongoDB 8** üzerine kurulur (`mcp-router` ve `indexer-worker` **Spring Boot 4.x.x / Java 21+**, `mcp-code` ve `mcp-docs` ise reuse edilen **Python MCP konteynerleri**dir). Öndeki **MCP Router (GW)**, LLM içermeyen deterministik bir ağ geçidi ve kontrol düzlemidir (Control Plane).

```mermaid
flowchart TB
    Dev["MCP Uyumlu AI Aracı (IDE / CLI)"] -->|"Streamable HTTP + API Key"| Router["mcp-router / GW (Spring Boot 4 + Embedded UI)"]
    Router <-->|"Users, Creds, API Keys, Sessions, Audit, Sync Jobs"| Mongo[("MongoDB 8")]
    Router -->|"Sync Tetikle / Durum Sorgula"| Worker["indexer-worker (Spring Boot 4)"]
    Worker <-->|"Credentials, Repo Filtreleri, Job Durumu"| Mongo

    Router -->|"X-Scope-Id + Tool Allowlist"| CodeMCP["mcp-code (Python / Graphify + JAR/NPM)"]
    Router -->|"X-Scope-Id + Tool Allowlist"| DocsMCP["mcp-docs (Python / SQLite FTS5)"]

    Worker -->|"Yazar / Günceller"| Vol[("/data/workspaces/<user_or_team>/")]
    Vol -.->|"Read-Only Mount"| CodeMCP
    Vol -.->|"Read-Only Mount"| DocsMCP

    Git["Git (Bitbucket / GitLab / GitHub)"] --> Worker
    Reg["Registry (Nexus / JFrog: JAR & NPM)"] --> Worker
    Files["Dokümanlar (File Server / Upload / Tech Docs)"] --> Worker
```

### Neden Router İçinde İkinci Bir LLM Yok?
- Canlı sorgu anında araya ikinci bir LLM koymak gecikmeyi ve paylaşımlı GPU yükünü **2 katına** çıkarır.
- Bağlı AI istemcisinin kendi agent döngüsü orkestrasyonu yapar; Router yalnızca **Auth, Scope Yönlendirme, Tool Filtreleme, Session Takibi, Audit ve Indexer Orkestrasyonu** görevlerini üstlenir.

---

## 3. Roller ve Sorumluluklar

### 3.1. Admin Rolü
- **Kullanıcı Yönetimi:** Yeni kullanıcı ekleme, pasifleştirme, ekip/scope atama.
- **MCP Backend Yönetimi (Yalnızca Admin):** Docker Compose / `bootstrap.yaml` üzerinden veya doğrudan Web UI'dan yeni MCP ekleme (aynı Docker ağı veya harici URL + opsiyonel auth token), silme ve açıp kapatma.
- **Agent'a Gidecek Veri & Tool Kontrolü:** Yeni bir MCP eklendiğinde **"Keşfet"** ile tool listesini çekip hangi uçların (`exposed_tools`) ve hangi profillerin (`tool_profiles`) agent'a açılacağını canlı olarak günceller; bağlı istemciler `tools/list` / `list_changed` ile güncel listeyi alır.

### 3.2. Normal Kullanıcı (`user`) Rolü
- **Kişisel Bağlantı Kimlik Bilgileri (Credentials):** Kullanıcı kendi hesabı altında Git (Bitbucket / GitLab / GitHub) ve Paket Yöneticisi (Nexus / JFrog) için **URL, kullanıcı adı ve token/şifre** tanımlayabilir (MongoDB'de şifreli tutulur).
- **MCP API Key Üretimi:** Kullanıcı kendi hesabına bağlı MCP erişimi için kişisel API Key (Bearer token) üretebilir, hazır `mcpServers` JSON ayarını kopyalayabilir ve istediğinde iptal (`revoke`) edebilir.
- **Kaynak, Branch & Filtre Tanımlama (Indexer Bağlantısı):**
  - Git sağlayıcısından gelen repoları **prefix/isim filtresiyle (örn. `x*`)** süzüp istediklerini seçer; her repo için hangi branch'in indeksleneceğini (`main`, `develop` vb.) belirler ve `last_indexed_commit` takibini görür.
  - Seçili repoların bağımlılıklarını kendi Nexus/JFrog credentials'ı ile çektirir.
  - Dokümanları için kendi File Server dizinlerini tanımlar veya arayüzden/agent'tan (`ingest_document`) dosya yükler (`mcp-hub/<user>/documents/`).
- **LLM Env (Opsiyonel):** Kendi modeli/URL'i için ortam değişkeni şablonu saklayabilir.

---

## 4. Servisler ve Akış

### 4.1. `mcp-router` (GW + Embedded Admin/User UI)
- **Embedded UI:** Ayrı Node/React build gerektirmeyen, `resources/static/` altında sunulan HTML/CSS/JS arayüzü.
- **GW ↔ Indexer İlişkisi:** Kullanıcı UI'dan repo seçtiğinde, doküman yüklediğinde veya "Sync Et" dediğinde GW ayarları MongoDB'ye kaydeder ve `indexer-worker`'ı HTTP/Job kuyruğu üzerinden tetikler.
- **Session State (`Mcp-Session-Id`) & Audit (MongoDB 8):** Oturum working-set'i, tekrarlı okuma engelleme ve her tool çağrısının süresi/karakter boyutu MongoDB `audit_logs` koleksiyonuna yazılır.

### 4.2. `mcp-code` (Kod Grafı & Bağımlılık API İndeksi)
- Seçili Git repoları **Graphify** (Tree-sitter, Pass 1 — **0 token / AI'sız**) ile taranıp `graph.json` üretilir.
- Nexus/JFrog'dan çekilen JAR (`-sources.jar` / `javap -public`) ve NPM (`.d.ts`) paketleri `libs_index.json`'a çıkarılır ve `import` ifadeleri üzerinden `USES_LIB_SYMBOL` bağı kurulur.
- **Sunulan Tool'lar:** `search_symbol`, `get_symbol_api`, `query_code_graph`, `find_usages`.

### 4.3. `mcp-docs` (Analiz, Mimari & Teknoloji Dokümanları)
- Word (`.docx`), PDF ve `.md` dosyaları `indexer-worker` tarafından temiz Markdown'a çevrilip başlık bazlı **SQLite FTS5 / BM25** ile indekslenir.
- **MD → Graph Bağlantısı (0 Token):** Üretilen `.md` dosyalarında geçen sınıf, FQCN, endpoint ve tablo adları `graph.json` içindeki kod düğümleriyle `DOCUMENTED_IN` / `MENTIONS` kenarıyla bağlanır.
- **Aşamalı Keşif:** `search_docs` (başlık + snippet), `get_doc_section` (yalnızca ilgili bölüm), `search_tech_docs` (versiyon etiketli framework dokümanları).

### 4.4. `indexer-worker` (Spring Boot 4.x.x — Rule-Based / AI'sız Ingestion & Sync)
- Tamamen **deterministik (rule-based)** çalışır; AI/LLM erişimi gerektirmez.
- MongoDB'den kullanıcının şifreli Git & Nexus/JFrog credentials'larını ve seçili repo/branch/doküman tanımlarını okur; JGit `lsRemote` ile commit SHA değişmediyse taramayı atlar.
- Git repolarını senkronize eder, `pom.xml`/`package.json` okuyup Nexus/JFrog'dan bağımlılıkları çeker, Graphify ve doküman ETL süreçlerini çalıştırarak `/data/workspaces/<scope>/` altına yazar.

### 4.5. Lokal Geliştirme vs. Merkezi Graph Tutarlılığı
- Merkezi graph her zaman seçili kararlı branch'i (`main`/`develop`) ve `indexed_commit` SHA'sını yansıtır; merge edilmemiş lokal değişiklikler merkezi graph'a karışmaz.
- Agent, `AGENT_RULES.md` gereği aktif repodaki `git diff` / lokal değişen dosyalar için kendi yerel diskini esas alır; diğer repolar, JAR'lar ve değişmeyen modüller için merkezi MCP'yi kullanır.

---

## 5. Offline Docker Build Kuralları

1. **Tek Parça Taşıma:** Tüm bağımlılıklar `--platform linux/amd64` ile image'a gömülüp `docker save` veya iç registry üzerinden taşınabilir.
2. **Modelleri Image'a Gömme:** ML modeli kullanılıyorsa build aşamasında indirilir (`HF_HUB_OFFLINE=1`); varsayılan olarak 0-ML-modeli PDFBox/POI tercih edilir.
3. **`javap` İçin JDK:** `mcp-code` ve `indexer-worker` image'ları JDK 21 tabanlıdır (`eclipse-temurin:21-jdk`).
4. **Stateless Image / Persistent Volume:** Kod ve araçlar image'da; repolar, JAR'lar, graflar, SQLite ve MongoDB 8 verisi Docker Volume'de durur.
