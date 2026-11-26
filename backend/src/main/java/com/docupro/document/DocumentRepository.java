package com.docupro.document;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentRepository {
    private final JdbcTemplate jdbc;

    public DocumentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void create(String id, String filename, String contentType, long size, String storedPath, String status) {
        jdbc.update("""
                INSERT INTO documents(id, filename, content_type, size_bytes, stored_path, status)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, filename, contentType, size, storedPath, status);
    }

    public void updateState(String id, String status, String error) {
        jdbc.update("UPDATE documents SET status = ?, error_message = ? WHERE id = ?",
                status, error, id);
    }

    public void failInterruptedJobs() {
        jdbc.update("""
                UPDATE documents
                SET status = 'failed', error_message = 'Processing was interrupted. Retry ingestion.'
                WHERE status = 'processing'
                """);
    }

    public void saveChunks(String documentId, List<String> chunks) {
        jdbc.update("DELETE FROM chunks WHERE document_id = ?", documentId);
        for (int i = 0; i < chunks.size(); i++) {
            jdbc.update("INSERT INTO chunks(document_id, ordinal, content) VALUES (?, ?, ?)",
                    documentId, i, chunks.get(i));
        }
        updateState(documentId, "ready", null);
    }

    public Optional<DocumentRecord> find(String id) {
        return jdbc.query("SELECT * FROM documents WHERE id = ?", this::map, id).stream().findFirst();
    }

    public List<DocumentRecord> list() {
        return jdbc.query("SELECT * FROM documents ORDER BY created_at DESC", this::map);
    }

    public List<ChunkRecord> allChunks() {
        return jdbc.query("""
                SELECT c.document_id, d.filename, c.ordinal, c.content
                FROM chunks c JOIN documents d ON d.id = c.document_id
                WHERE d.status = 'ready'
                ORDER BY c.document_id, c.ordinal
                """, (rs, row) -> new ChunkRecord(
                rs.getString("document_id"), rs.getString("filename"),
                rs.getInt("ordinal"), rs.getString("content")));
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM documents WHERE id = ?", id);
    }

    public String storedPath(String id) {
        return jdbc.queryForObject("SELECT stored_path FROM documents WHERE id = ?", String.class, id);
    }

    private DocumentRecord map(ResultSet rs, int row) throws SQLException {
        return new DocumentRecord(
                rs.getString("id"), rs.getString("filename"),
                rs.getString("content_type"), rs.getLong("size_bytes"),
                rs.getString("status"), rs.getString("error_message"),
                rs.getTimestamp("created_at").toInstant());
    }

    public record ChunkRecord(String documentId, String filename, int ordinal, String content) {
    }
}
