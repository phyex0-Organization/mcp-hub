# MCP Hub — Takım & Grup Çalışmaları İçin Merkezi MCP Platformu

MCP destekleyen **herhangi bir AI geliştirme aracında** (IDE eklentileri, CLI coding agent'ları vb.) ve **herhangi bir dil modelinde (LLM)** yaşanan **context şişmesi**, **düşük token/sn performansı**, **JAR/bağımlılık açma maliyeti** ve **model bilgi kesim tarihi (cutoff)** problemlerini çözmek için tasarlanmış, ekip/grup çalışmalarına uygun merkezi **MCP Router ve Bilgi İndeksleme Platformu**.

İnternet bağlantısı olmadan (tamamen offline) çalışabildiği gibi hibrit ve bulut ortamlara da kolayca uyum sağlar; küçük/lokal modellerde bile nokta atışı bağlam sunarak yüksek tutarlılık ve hız sağlar.

## Klasör Yapısı

```text
mcp-hub/
├── ARCHITECTURE.md               # Detaylı sistem mimarisi, veri akışı, güvenlik ve yol haritası
├── TECH_STACK.md                 # Teknoloji envanteri ve Docker build/taşıma akışı
├── README.md
├── deploy/
│   ├── bootstrap.example.yaml    # İlk kurulum YAML konfigürasyon örneği
│   └── docker-compose.example.yaml
├── docs/
│   ├── MONGO_COLLECTIONS.md      # MongoDB 8 koleksiyon ve indeks tasarımı
│   └── AGENT_RULES.md.template   # Tüm AI araçları (AGENTS.md, CLAUDE.md, .cursorrules vb.) için kural şablonu
├── router/                       # MCP Router (Streamable HTTP) + Admin UI + Auth/Token + Audit
├── mcp-code/                     # Kod & Bağımlılık Grafı MCP (Graphify + JAR/NPM API indeksi)
├── mcp-docs/                     # Doküman & Teknoloji Docs MCP (Word/PDF/MD + versiyonlu docs FTS5)
└── indexer-worker/               # Arka plan ingestion/sync işçisi (Git, Nexus/JFrog, File Server)
```

## Başlangıç

Mimari detaylar ve uygulama fazları için [ARCHITECTURE.md](./ARCHITECTURE.md) dosyasına bakın.
