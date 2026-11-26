package com.docupro.document;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeSearchService {
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "for", "from",
            "how", "in", "is", "it", "of", "on", "or", "that", "the", "this",
            "to", "was", "what", "when", "where", "which", "who", "why", "with");

    private final DocumentRepository documents;
    private final JdbcTemplate jdbc;

    public KnowledgeSearchService(DocumentRepository documents, JdbcTemplate jdbc) {
        this.documents = documents;
        this.jdbc = jdbc;
    }

    public List<Passage> search(String query) {
        if (query == null || query.isBlank() || query.length() > 8000) {
            throw new IllegalArgumentException("Search query must contain 1 to 8,000 characters.");
        }
        List<String> terms = Arrays.stream(query.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
                .filter(term -> term.length() > 1 && !STOP_WORDS.contains(term))
                .distinct()
                .toList();
        if (terms.isEmpty()) return List.of();

        int topK = jdbc.queryForObject(
                "SELECT CAST(setting_value AS INTEGER) FROM app_settings WHERE setting_key = ?",
                Integer.class, "retrieval_top_k");
        int minimumMatches = jdbc.queryForObject(
                "SELECT CAST(setting_value AS INTEGER) FROM app_settings WHERE setting_key = ?",
                Integer.class, "minimum_term_matches");
        return documents.allChunks().stream()
                .map(chunk -> new ScoredChunk(chunk, score(chunk.content(), terms)))
                .filter(hit -> hit.score() >= minimumMatches)
                .sorted(Comparator.comparingInt(ScoredChunk::score).reversed())
                .limit(topK)
                .map(hit -> new Passage(
                        hit.chunk().documentId(),
                        hit.chunk().filename(),
                        hit.chunk().ordinal() + 1,
                        excerpt(hit.chunk().content()),
                        hit.chunk().content()))
                .toList();
    }

    private int score(String content, List<String> terms) {
        String normalized = content.toLowerCase(Locale.ROOT);
        return (int) terms.stream().filter(normalized::contains).count();
    }

    private String excerpt(String content) {
        return content.length() <= 260 ? content : content.substring(0, 257) + "...";
    }

    private record ScoredChunk(DocumentRepository.ChunkRecord chunk, int score) {
    }

    public record Passage(String documentId, String filename, int excerptNumber, String excerpt, String content) {
    }
}
