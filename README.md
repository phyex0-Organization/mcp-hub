# MCP Hub — Kapalı Ağ AI Geliştirme Altyapısı

Kapalı (air-gapped) ağ ortamında **Claude Code + `glm-5.3-flash`** (ve benzeri lokal/açık kaynak modeller) ile yazılım geliştirirken yaşanan **context şişmesi**, **token/sn düşüşü**, **JAR açma maliyeti** ve **model bilgi kesim tarihi (cutoff)** problemlerini çözmek için tasarlanmış, ekip/tenant izoleli merkezi **MCP Router ve Bilgi İndeksleme Platformu**.

## Klasör Yapısı

```text
mcp-hub/
├── ARCHITECTURE.md               # Detaylı sistem mimarisi, veri akışı, güvenlik ve yol haritası
├── README.md
├── deploy/
│   ├── bootstrap.example.yaml    # İlk kurulum YAML konfigürasyon örneği
│   └── docker-compose.example.yaml
├── docs/
│   └── CLAUDE.md.template        # Projelerde kullanılacak token-tasarruflu CLAUDE.md şablonu
├── router/                       # MCP Router (Streamable HTTP) + Admin UI + Auth/Token + Audit
├── mcp-code/                     # Kod & Bağımlılık Grafı MCP (Graphify + JAR/NPM API indeksi)
├── mcp-docs/                     # Doküman & Teknoloji Docs MCP (AKD + versiyonlu docs FTS5)
└── indexer-worker/               # Arka plan ingestion/sync işçisi (Git, Nexus/JFrog, File Server)
```

## Başlangıç

Mimari detaylar ve uygulama fazları için [ARCHITECTURE.md](./ARCHITECTURE.md) dosyasına bakın.
