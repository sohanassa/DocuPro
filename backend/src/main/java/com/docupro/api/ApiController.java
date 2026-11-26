package com.docupro.api;

import com.docupro.chat.ChatService;
import com.docupro.chat.ChatService.ChatResponse;
import com.docupro.document.DocumentRecord;
import com.docupro.document.DocumentService;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ApiController {
    private final DocumentService documents;
    private final ChatService chat;
    private final JdbcTemplate jdbc;
    private final String modelBaseUrl;
    private final String workerUrl;
    private final String model;
    private final RestClient worker;
    private final HttpClient healthClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1)).build();

    public ApiController(
            DocumentService documents,
            ChatService chat,
            JdbcTemplate jdbc,
            RestClient worker,
            @Value("${spring.ai.openai.base-url}") String modelBaseUrl,
            @Value("${spring.ai.openai.chat.options.model}") String model,
            @Value("${docupro.worker-url}") String workerUrl) {
        this.documents = documents;
        this.chat = chat;
        this.jdbc = jdbc;
        this.worker = worker;
        this.modelBaseUrl = modelBaseUrl;
        this.model = model;
        this.workerUrl = workerUrl;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        boolean database = Boolean.TRUE.equals(jdbc.queryForObject("SELECT TRUE", Boolean.class));
        boolean modelAvailable = isAvailable(modelBaseUrl, "/models");
        boolean workerAvailable = isAvailable(workerUrl, "/health");
        return Map.of(
                "status", "ok",
                "database", database ? "connected" : "unavailable",
                "model", model,
                "modelBaseUrl", modelBaseUrl,
                "modelRuntime", modelAvailable ? "connected" : "unavailable",
                "worker", workerAvailable ? "connected" : "unavailable");
    }

    private boolean isAvailable(String baseUrl, String path) {
        try {
            String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            return healthClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() < 400;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    @GetMapping("/api/documents")
    public List<DocumentRecord> listDocuments() {
        return documents.list();
    }

    @PostMapping("/api/documents")
    public DocumentRecord upload(@RequestParam("file") MultipartFile file) {
        return documents.ingest(file);
    }

    @GetMapping("/api/documents/{id}")
    public DocumentRecord getDocument(@PathVariable String id) {
        return documents.get(id);
    }

    @PostMapping("/api/documents/{id}/retry")
    public DocumentRecord retryDocument(@PathVariable String id) {
        return documents.retry(id);
    }

    @DeleteMapping("/api/documents/{id}")
    public Map<String, String> deleteDocument(@PathVariable String id) {
        documents.delete(id);
        return Map.of("status", "deleted");
    }

    @PostMapping("/api/chat")
    public ChatResponse chat(@RequestBody ChatRequest request) {
        try {
            return chat.ask(request.question());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The local model could not answer. Check that Bionic is running and that the configured OpenAI-compatible URL and model identifier are correct.");
        }
    }

    @PostMapping("/api/export")
    public ResponseEntity<byte[]> export(@RequestBody ExportRequest request) {
        if (request.text() == null || request.text().length() > 100_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Draft must contain no more than 100,000 characters.");
        }
        try {
            ExportResult result = worker.post()
                    .uri("/export")
                    .body(request)
                    .retrieve()
                    .body(ExportResult.class);
            if (result == null) throw new IllegalStateException("Export worker returned no result.");
            byte[] data = Base64.getDecoder().decode(result.contentBase64());
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(result.contentType()))
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + result.filename() + "\"")
                    .body(data);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Could not create that export. Check the document worker and its optional export dependencies.");
        }
    }

    @GetMapping("/api/settings")
    public Map<String, Object> settings() {
        Integer days = jdbc.queryForObject(
                "SELECT CAST(setting_value AS INTEGER) FROM app_settings WHERE setting_key = ?",
                Integer.class, "conversation_retention_days");
        return Map.of("conversationRetentionDays", days == null ? 30 : days);
    }

    @PatchMapping("/api/settings")
    public Map<String, Object> updateSettings(@RequestBody SettingsRequest request) {
        if (request.conversationRetentionDays() != null) {
            if (!List.of(7, 30, 90, -1).contains(request.conversationRetentionDays())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Retention must be 7, 30, 90, or -1 (never expire) days.");
            }
            saveSetting("conversation_retention_days", request.conversationRetentionDays());
        }
        if (request.conversationRetentionDays() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No supported setting was provided.");
        }
        return settings();
    }

    @GetMapping("/api/knowledge-base/settings")
    public Map<String, Object> knowledgeBaseSettings() {
        return Map.of(
                "retrievalTopK", readSetting("retrieval_top_k"),
                "minimumTermMatches", readSetting("minimum_term_matches"));
    }

    @PatchMapping("/api/knowledge-base/settings")
    public Map<String, Object> updateKnowledgeBaseSettings(
            @RequestBody KnowledgeBaseSettingsRequest request) {
        if (request.retrievalTopK() == null && request.minimumTermMatches() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No supported setting was provided.");
        }
        if (request.retrievalTopK() != null) {
            if (!List.of(3, 5, 8, 10).contains(request.retrievalTopK())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Retrieval results must be 3, 5, 8, or 10.");
            }
        }
        if (request.minimumTermMatches() != null) {
            if (!List.of(1, 2, 3).contains(request.minimumTermMatches())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Minimum term matches must be 1, 2, or 3.");
            }
        }
        if (request.retrievalTopK() != null) {
            saveSetting("retrieval_top_k", request.retrievalTopK());
        }
        if (request.minimumTermMatches() != null) {
            saveSetting("minimum_term_matches", request.minimumTermMatches());
        }
        return knowledgeBaseSettings();
    }

    private Integer readSetting(String key) {
        return jdbc.queryForObject(
                "SELECT CAST(setting_value AS INTEGER) FROM app_settings WHERE setting_key = ?",
                Integer.class, key);
    }

    private void saveSetting(String key, Integer value) {
        jdbc.update("""
                MERGE INTO app_settings(setting_key, setting_value) KEY(setting_key)
                VALUES (?, ?)
                """, key, value.toString());
    }

    public record ChatRequest(String question) {
    }

    public record SettingsRequest(Integer conversationRetentionDays) {
    }

    public record KnowledgeBaseSettingsRequest(Integer retrievalTopK, Integer minimumTermMatches) {
    }

    public record ExportRequest(String text, String format) {
    }

    public record ExportResult(String filename,
                               @JsonProperty("contentType") String contentType,
                               @JsonProperty("contentBase64") String contentBase64) {
    }
}
