# MCP Hub — Mimari Tasarım Dokümanı

## 1. Problem Tanımı ve Kısıtlar

- **Ortam Esnekliği (Offline-First & Hibrit):** İnternet bağlantısı olmadan da lokal modellerle ya da standart ağlarda harici LLM'lerle kolayca çalışır.
- **Model & Araç Bağımsız Verimlilik:** Özellikle context penceresi veya token/sn hızı sınırlı modellerde gereksiz dosya taramayı önleyerek her MCP uyumlu araçta (IDE veya CLI agent'ları) yüksek hız ve tutarlılık sağlar.
- **Grup & Ekip Çalışmasına Uygunluk:** Birden fazla ekip ortak sunucuyu güvenle paylaşabilir; her ekip kendi Git repoları, bağımlılıkları ve dokümanlarıyla izole kalırken ekip içi tüm üyeler aynı güncel bilgi havuzundan beslenir.
- **Tekrarlı Okuma & JAR Maliyeti:** Agent her görevde dosyaları baştan sona okumak veya iç Nexus/JFrog JAR'larını açmak yerine tek çağrıda yapısal özet ve imza alır.
- **Model Cutoff Problemi:** Sabit ağırlıklı modeller güncel framework (örn. Spring Boot 4.x) API'lerini veya kurum içi kütüphaneleri doküman + JAR indeksinden doğrular.

---

## 2. Yüksek Seviyeli Mimari

Sistem **4 ana Docker servisi** ve **MongoDB 8** üzerine kurulur (`mcp-router` ve `indexer-worker` **Spring Boot 4.x.x / Java 21+**, `mcp-code` ve `mcp-docs` ise reuse edilen **Python MCP konteynerleri**dir). Öndeki **MCP Router**, LLM içermeyen deterministik bir ağ geçidi ve kontrol düzlemidir (Control Plane).

```mermaid
flowchart TB
    Dev["MCP Uyumlu AI Aracı (IDE / CLI)"] -->|Streamable HTTP + Bearer Token| Router["mcp-router (Gateway + Admin UI)"]
    Router -->|Session + RBAC + Audit| Mongo[("MongoDB 8")]
    Router -->|Tenant & Tool Allowlist| CodeMCP["mcp-code (Graphify + JAR/NPM)"]
    Router -->|Tenant & Tool Allowlist| DocsMCP["mcp-docs (Docs + Tech Docs FTS5)"]

    Worker["indexer-worker (Cron / Webhook / Upload)"] -->|Yazar| Vol[("/data/tenants/<team_id>/")]
    Vol -->|Read-Only Mount| CodeMCP
    Vol -->|Read-Only Mount| DocsMCP

    Git["Git (Bitbucket / GitLab / GitHub)"] --> Worker
    Reg["Registry (Nexus / JFrog: JAR & NPM)"] --> Worker
    Files["Dokümanlar (File Server / Masaüstü Upload / Tech Docs)"] --> Worker
```

### Neden Router İçinde İkinci Bir LLM Yok?
- Canlı sorgu anında araya ikinci bir LLM koymak gecikmeyi ve paylaşımlı GPU yükünü **2 katına** çıkarır.
- Bağlı AI istemcisinin kendi agent döngüsü orkestrasyonu yapar; Router yalnızca **Auth, Tenant Yönlendirme, Tool Filtreleme, Session Takibi ve Audit** görevlerini üstlenir.

---

## 3. Servisler ve Sorumluluklar

### 3.1. `mcp-router` (Gateway + Admin Control Plane)
- **Tek Endpoint:** Geliştiriciler kullandıkları herhangi bir MCP destekli IDE/CLI aracına tek bir `Streamable HTTP` adresi bağlar.
- **Default Admin & Kullanıcı Yaşam Döngüsü:**
  1. İlk açılışta env/config üzerinden default `admin` hesabı MongoDB 8'e yazılır (`Argon2`/`BCrypt` hash).
  2. Admin embedded Web UI'dan giriş yapıp **Ekip (`tenant`)** + Git/Nexus servis hesaplarını ve **Geliştirici (`developer`)** kullanıcılarını oluşturur.
  3. Geliştirici kendi hesabıyla Web UI'a girip (admin sekmelerini görmeden) **MCP Bearer Token** üretir, doküman yükleyebilir, opsiyonel `llm_env` ayarını alır ve kendi audit kayıtlarını görür.
  4. Geliştiricinin IDE/CLI aracı `POST /mcp` ucuna `Authorization: Bearer mcp_...` ile bağlanır; Router token'dan kullanıcıyı ve ekibini otomatik çözer.
- **Agent MCP Token Üretimi:** Ekrandan kullanıcı/ekip bazlı Bearer token üretilir (`sha256` hash'i DB'de tutulur). Kullanıcıya herhangi bir MCP istemcisine yapıştırabileceği hazır JSON/CLI bağlantı ayarı verilir. Token istendiğinde tek tıkla iptal (`revoke`) edilebilir.
- **Profil / Tool Allowlist:** Arka MCP'lerdeki tüm tool'lar değil, yalnızca aktif profile (örn. `backend-dev`) tanımlı sade 5–7 tool modele açılır.
- **Session State (`Mcp-Session-Id`):**
  - Aktif proje / bağımlılık versiyonları (working set) oturum boyunca hatırlanır.
  - Aynı oturumda tekrarlanan büyük sınıf/doküman okumaları tespit edilip kısa özet/referans ile context korunur.
- **Audit Log (MongoDB 8):** Kim, hangi ekiple, ne zaman, hangi tool'u, hangi parametrelerle çağırdı, kaç ms sürdü ve kaç karakter döndü kayıt altına alınır.

### 3.2. `mcp-code` (Kod Grafı & Bağımlılık API İndeksi)
- **Kaynak Kodlar (Git):** Bitbucket, GitLab veya GitHub'dan çekilen repolar **Graphify** (Tree-sitter, Pass 1 — **0 token / AI'sız**) ile taranıp `graph.json` üretilir.
  - *Önemli:* `application*.yml`, `db/migration/*.sql`, `openapi.yaml` dosyalarının indeksten hariç tutulmaması (secret'lar maskelenerek) sağlanır.
- **JAR Bağımlılıkları (Nexus / JFrog):**
  - `-sources.jar` varsa doğrudan açılıp Graphify'a verilir.
  - Sadece binary `.jar` varsa `javap -public` veya offline decompiler (`vineflower.jar` / `cfr.jar`) ile stub `.java` imzaları üretilip indekslenir.
- **NPM Paketleri (`.tgz`):** Paket içindeki `.d.ts` (TypeScript tip tanımları) ve kaynak dosyalar doğrudan indekslenir.
- **Cross-Linking (Modül ↔ Kütüphane Bağı):**
  - `pom.xml` / `build.gradle` / `package.json` manifestlerinden `module ──DEPENDS_ON──▶ lib:coord:version` bağı çıkarılır.
  - Graphify'ın çıkardığı `import` ifadeleri ile kütüphane indeksindeki FQCN'ler eşleştirilerek `file ──USES_SYMBOL──▶ lib#Class` bağlantısı kurulur. Bu sayede hem **Kod → JAR** hem **JAR → Etkilenen Tüm Repolar** sorgusu yapılır.
- **Sunulan Tool'lar:** `search_symbol`, `get_symbol_api`, `query_code_graph`, `find_usages`.

### 3.3. `mcp-docs` (Analiz, Mimari & Teknoloji Dokümanları)
- **Dönüştürme (ETL):** Word (`.docx`), PDF ve `.md` dosyaları `indexer-worker` tarafından temiz Markdown'a çevrilir (`markitdown` + `pymupdf` / `python-docx` veya modeli image'a gömülmüş `docling`).
- **İndeksleme:** Başlık hiyerarşisine göre bölünüp **SQLite FTS5 / BM25** ile indekslenir (GPU gerektirmez, milisaniyede yanıt verir). Opsiyonel olarak ileride lokal embedding (`bge-m3`) eklenebilir.
- **Aşamalı Keşif (Progressive Disclosure):**
  - `search_docs(query)` sadece doküman başlıklarını, bölüm yolunu ve 2–3 satırlık snippet'i döner.
  - `get_doc_section(doc_id, section_id)` yalnızca seçilen alt başlığın metnini/tablosunu döner; 40 sayfalık Word/PDF context'e dökülmez.
- **Versiyonlu Teknoloji Dokümanları:** Spring Boot, React vb. teknolojilerin `.md` / `llms.txt` dokümanları `tech:version` etiketiyle (`spring-boot:3.4`) indekslenir (`search_tech_docs`).
- **Hafif İş Sözlüğü (`GLOSSARY`):** Ağır bir RDF/OWL ontolojisi yerine, dokümanlardaki iş terimleri ile kod sınıf adlarını bağlayan hafif bir eşanlamlılar/kavram eşleştirme tablosu tutulur (ör. `"Tahsilat Emri"` ↔ `CollectionInstruction`).

### 3.4. `indexer-worker` (Offline Besleme Hattı)
- Canlı MCP servislerinden bağımsız çalışır; indeksleme sırasında sorguları bloklamaz.
- Git (cron/webhook), Nexus/JFrog (`mvn`/`npm`), File Server (NFS/SMB mount) ve Admin UI/CLI üzerinden yüklenen tekil dosyaları hash kontrolüyle işler.
- Sonuçları `/data/tenants/<team_id>/` altındaki volume'e yazar.

---

## 4. Güvenlik ve Ekip İzolasyonu (Tenant Modeli)

- **Servis Kullanıcısı Modeli:** Her ekibin Git, Nexus ve File Server için salt-okunur 1 servis hesabı tanımlanır. Bireysel geliştirici şifreleri sunucuda tutulmaz.
- **Fiziksel İzolasyon (`/data/tenants/<team_id>/`):** Her ekibin indekslenmiş repoları, JAR indeksleri ve doküman veritabanı kendi klasöründe tutulur. X ekibi kendi kaynaklarına eklemediği hiçbir repo, JAR veya dokümanı göremez.
- **Config + UI Uyumu:** İlk kurulum `bootstrap.yaml` ile yapılır; ardından MongoDB 8 tek gerçek kaynak olur ve tüm ayarlar Admin UI üzerinden canlı yönetilir.

---

## 5. Offline Docker Build Kuralları

1. **Tek Parça Taşıma:** Tüm bağımlılıklar dışarıda `--platform linux/amd64` ile image'a gömülüp `docker save` / iç Harbor-Nexus registry üzerinden içeri alınır.
2. **Modelleri Image'a Gömme:** `docling` kullanılacaksa ML modelleri build aşamasında indirilip `HF_HUB_OFFLINE=1` verilir (veya sıfır-model `markitdown`/`pymupdf` tercih edilir).
3. **`javap` İçin JDK:** `mcp-code` ve `indexer-worker` image'ları JRE değil **JDK** tabanlı olmalıdır (`eclipse-temurin:21-jdk`). Offline decompiler (`vineflower.jar` / `cfr.jar`) build sırasında `/opt/tools/` altına konur.
4. **Stateless Image / Persistent Volume:** Kod ve araçlar image'da; repolar, JAR'lar, graflar, SQLite ve MongoDB 8 verisi Docker Volume'de durur.

---

## 6. Uygulama Yol Haritası

- **Faz 1 (MVP):**
  - `mcp-router`: Spring Boot 4.x.x + MongoDB 8 (Default Admin, Ekip/Kullanıcı CRUD, LLM Env, Bearer Token üretimi/iptali, Audit log, `bootstrap.yaml` loader).
  - `mcp-docs`: Word/PDF/MD → Markdown + SQLite FTS5 (`search_docs`, `get_doc_section`).
  - `mcp-code`: 1 Git reposu + `javap`/Graphify ile temel sembol/graf sorgulama.
  - Docker Compose ile yerel/sunucu testi ve hedef LLM üzerinde token/sn & doğruluk ölçümü.
- **Faz 2 (Otomasyon & Bağımlılık Linker):**
  - `indexer-worker` cron/webhook senkronizasyonu.
  - Maven/Gradle/NPM manifest çözümleme + Nexus/JFrog'dan otomatik çekme + `USES_SYMBOL` cross-linking.
  - Teknoloji dokümanları (`tech:version`) ve `GLOSSARY` desteği.
- **Faz 3 (Admin UI & Gelişmiş Yönetim):**
  - Web UI (Ekip/Kullanıcı/Token yönetimi, hazır MCP bağlantı ayarı kopyalama, masaüstü dosya upload, Audit & Session istatistik ekranı, Profil/Tool allowlist yönetimi).
  - İleride yeni MCP ekleme (Jira, PostgreSQL read-only vb.).
