package com.mcphub.worker.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class DocsEtlService {
    private static final Set<String> SUPPORTED = Set.of(".md", ".markdown", ".txt", ".pdf", ".docx");
    private static final Pattern HEADING = Pattern.compile("^(#{1,3})\\s+(.+)$");

    public record Section(String id, String heading, String content) {}

    public boolean indexFile(Path tenantsRoot, String workspaceId, Path file, String techTag) {
        if (!Files.isRegularFile(file)) return false;
        String name = file.getFileName().toString().toLowerCase();
        if (SUPPORTED.stream().noneMatch(name::endsWith)) return false;

        try {
            byte[] raw = Files.readAllBytes(file);
            String hash = sha256(raw);
            String docId = sha256(file.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 16);

            Path docsDir = tenantsRoot.resolve(workspaceId).resolve("docs");
            Files.createDirectories(docsDir);
            Path dbPath = docsDir.resolve("docs.db");

            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
                ensureSchema(conn);
                try (PreparedStatement ps = conn.prepareStatement("SELECT content_hash FROM documents WHERE doc_id = ?")) {
                    ps.setString(1, docId);
                    ResultSet rs = ps.executeQuery();
                    if (rs.next() && hash.equals(rs.getString(1))) {
                        return false;
                    }
                }

                String md = extractMarkdown(file);
                if (md.isBlank()) return false;

                // Also persist extracted .md copy for MD->Graph linking
                Path mdCache = docsDir.resolve("extracted_md").resolve(docId + ".md");
                Files.createDirectories(mdCache.getParent());
                Files.writeString(mdCache, md, StandardCharsets.UTF_8);

                List<Section> sections = splitSections(md, file.getFileName().toString());
                conn.setAutoCommit(false);

                // Delete old FTS entries
                try (PreparedStatement sel = conn.prepareStatement("SELECT rowid, heading_path, content FROM doc_sections WHERE doc_id = ?")) {
                    sel.setString(1, docId);
                    ResultSet rs = sel.executeQuery();
                    while (rs.next()) {
                        try (PreparedStatement ftsDel = conn.prepareStatement(
                                "INSERT INTO sections_fts(sections_fts, rowid, doc_id, heading_path, content) VALUES('delete', ?, ?, ?, ?)")) {
                            ftsDel.setLong(1, rs.getLong(1));
                            ftsDel.setString(2, docId);
                            ftsDel.setString(3, rs.getString(2));
                            ftsDel.setString(4, rs.getString(3));
                            ftsDel.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM doc_sections WHERE doc_id = ?")) {
                    del.setString(1, docId);
                    del.executeUpdate();
                }

                try (PreparedStatement insDoc = conn.prepareStatement(
                        "INSERT OR REPLACE INTO documents(doc_id, title, source_path, tech_tag, content_hash) VALUES (?, ?, ?, ?, ?)")) {
                    insDoc.setString(1, docId);
                    insDoc.setString(2, file.getFileName().toString());
                    insDoc.setString(3, file.toString());
                    insDoc.setString(4, techTag != null ? techTag : "");
                    insDoc.setString(5, hash);
                    insDoc.executeUpdate();
                }

                for (Section s : sections) {
                    long rowId;
                    try (PreparedStatement insSec = conn.prepareStatement(
                            "INSERT INTO doc_sections(doc_id, section_id, heading_path, content) VALUES (?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        insSec.setString(1, docId);
                        insSec.setString(2, s.id());
                        insSec.setString(3, s.heading());
                        insSec.setString(4, s.content());
                        insSec.executeUpdate();
                        ResultSet gk = insSec.getGeneratedKeys();
                        gk.next();
                        rowId = gk.getLong(1);
                    }
                    try (PreparedStatement insFts = conn.prepareStatement(
                            "INSERT INTO sections_fts(rowid, doc_id, heading_path, content) VALUES (?, ?, ?, ?)")) {
                        insFts.setLong(1, rowId);
                        insFts.setString(2, docId);
                        insFts.setString(3, s.heading());
                        insFts.setString(4, s.content());
                        insFts.executeUpdate();
                    }
                }
                conn.commit();
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    public int indexDirectory(Path tenantsRoot, String workspaceId, Path dir, String techTag) {
        if (!Files.exists(dir)) return 0;
        int count = 0;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                if (indexFile(tenantsRoot, workspaceId, p, techTag)) count++;
            }
        } catch (Exception ignored) {}
        return count;
    }

    private void ensureSchema(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE IF NOT EXISTS documents (
                    doc_id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    source_path TEXT NOT NULL,
                    tech_tag TEXT DEFAULT '',
                    content_hash TEXT NOT NULL
                );
                """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS doc_sections (
                    rowid INTEGER PRIMARY KEY AUTOINCREMENT,
                    doc_id TEXT NOT NULL,
                    section_id TEXT NOT NULL,
                    heading_path TEXT NOT NULL,
                    content TEXT NOT NULL,
                    UNIQUE(doc_id, section_id)
                );
                """);
            st.execute("""
                CREATE VIRTUAL TABLE IF NOT EXISTS sections_fts USING fts5(
                    doc_id UNINDEXED,
                    heading_path,
                    content,
                    content='doc_sections',
                    content_rowid='rowid'
                );
                """);
        }
    }

    private String extractMarkdown(Path file) throws Exception {
        String lower = file.getFileName().toString().toLowerCase();
        if (lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt")) {
            return Files.readString(file, StandardCharsets.UTF_8);
        }
        if (lower.endsWith(".pdf")) {
            try (PDDocument doc = Loader.loadPDF(file.toFile())) {
                PDFTextStripper stripper = new PDFTextStripper();
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i <= doc.getNumberOfPages(); i++) {
                    stripper.setStartPage(i);
                    stripper.setEndPage(i);
                    sb.append("## Sayfa ").append(i).append("\n\n").append(stripper.getText(doc)).append("\n\n");
                }
                return sb.toString();
            }
        }
        if (lower.endsWith(".docx")) {
            try (InputStream in = Files.newInputStream(file); XWPFDocument doc = new XWPFDocument(in)) {
                StringBuilder sb = new StringBuilder();
                for (XWPFParagraph p : doc.getParagraphs()) {
                    String txt = p.getText().trim();
                    if (txt.isEmpty()) continue;
                    String style = p.getStyle() != null ? p.getStyle().toLowerCase() : "";
                    if (style.contains("heading1") || style.equals("1")) sb.append("# ").append(txt).append("\n");
                    else if (style.contains("heading2") || style.equals("2")) sb.append("## ").append(txt).append("\n");
                    else if (style.contains("heading3") || style.equals("3")) sb.append("### ").append(txt).append("\n");
                    else sb.append(txt).append("\n");
                }
                for (XWPFTable t : doc.getTables()) {
                    var rows = t.getRows();
                    for (int r = 0; r < rows.size(); r++) {
                        var cells = rows.get(r).getTableCells().stream()
                                .map(c -> c.getText().trim().replace("\n", " ")).toList();
                        sb.append("| ").append(String.join(" | ", cells)).append(" |\n");
                        if (r == 0) sb.append("| ").append(String.join(" | ", Collections.nCopies(cells.size(), "---"))).append(" |\n");
                    }
                }
                return sb.toString();
            }
        }
        return "";
    }

    private List<Section> splitSections(String md, String fallbackTitle) {
        List<Section> list = new ArrayList<>();
        String currentHeading = fallbackTitle;
        StringBuilder buf = new StringBuilder();
        int idx = 0;

        for (String line : md.split("\r?\n")) {
            Matcher m = HEADING.matcher(line);
            if (m.matches()) {
                if (!buf.isEmpty()) {
                    String c = buf.toString().trim();
                    if (!c.isEmpty()) list.add(new Section("s" + (idx++), currentHeading, c));
                    buf.setLength(0);
                }
                currentHeading = m.group(2).trim();
            }
            buf.append(line).append("\n");
        }
        if (!buf.isEmpty()) {
            String c = buf.toString().trim();
            if (!c.isEmpty()) list.add(new Section("s" + idx, currentHeading, c));
        }
        return list;
    }

    private String sha256(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
