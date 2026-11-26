package com.docupro.document;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.http.HttpStatus;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.core.task.TaskExecutor;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DocumentService {
    private static final Set<String> ALLOWED_EXTENSIONS =
            Set.of("pdf", "docx", "txt", "md", "markdown", "html", "htm");

    private final DocumentRepository repository;
    private final RestClient worker;
    private final TaskExecutor ingestionExecutor;
    private final ObjectMapper objectMapper;
    private final long maxUploadBytes;
    private final Path documentDirectory;

    public DocumentService(
            DocumentRepository repository,
            RestClient workerClient,
            @org.springframework.beans.factory.annotation.Qualifier("ingestionExecutor")
            TaskExecutor ingestionExecutor,
            ObjectMapper objectMapper,
            @Value("${docupro.max-upload-bytes}") long maxUploadBytes,
            @Value("${DOCUPRO_DATA_DIR:../.data}") String dataDirectory) {
        this.repository = repository;
        this.worker = workerClient;
        this.ingestionExecutor = ingestionExecutor;
        this.objectMapper = objectMapper;
        this.maxUploadBytes = maxUploadBytes;
        this.documentDirectory = Path.of(dataDirectory).toAbsolutePath().normalize().resolve("documents");
    }

    public DocumentRecord ingest(MultipartFile file) {
        String filename = safeFilename(file.getOriginalFilename());
        String extension = extensionOf(filename);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Supported file types: PDF, DOCX, TXT, Markdown, and HTML.");
        }
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The uploaded file is empty.");
        }
        if (file.getSize() > maxUploadBytes) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "Each file must be 50 MB or smaller.");
        }

        String id = UUID.randomUUID().toString();
        Path storedFile = documentDirectory.resolve(id + "." + extension);
        try {
            Files.createDirectories(documentDirectory);
            byte[] content = file.getBytes();
            Files.write(storedFile, content);
            repository.create(id, filename, safeContentType(file.getContentType()),
                    file.getSize(), storedFile.toString(), "processing");
            enqueue(id, filename, safeContentType(file.getContentType()), storedFile);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Could not store the uploaded file locally.");
        } catch (RuntimeException e) {
            try {
                Files.deleteIfExists(storedFile);
            } catch (IOException cleanupError) {
                e.addSuppressed(cleanupError);
            }
            throw e;
        }
        return repository.find(id).orElseThrow();
    }

    public List<DocumentRecord> list() {
        return repository.list();
    }

    public DocumentRecord get(String id) {
        return repository.find(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found."));
    }

    public void delete(String id) {
        get(id);
        String storedPath = repository.storedPath(id);
        try {
            Files.deleteIfExists(Path.of(storedPath).normalize());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Could not remove the stored source file.");
        }
        repository.delete(id);
    }

    public DocumentRecord retry(String id) {
        DocumentRecord document = get(id);
        if (!"failed".equals(document.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only failed ingestion jobs can be retried.");
        }
        try {
            Path storedFile = Path.of(repository.storedPath(id)).normalize();
            if (!Files.isRegularFile(storedFile) || !Files.isReadable(storedFile)) {
                throw new IOException("Stored file is missing.");
            }
            repository.updateState(id, "processing", null);
            enqueue(id, document.filename(), document.contentType(), storedFile);
            return get(id);
        } catch (IOException e) {
            repository.updateState(id, "failed", "The stored source file is missing or unreadable.");
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "The stored source file is missing or unreadable.");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void markInterruptedJobsForRetry() {
        repository.failInterruptedJobs();
    }

    private void enqueue(String id, String filename, String contentType, Path storedFile) {
        try {
            ingestionExecutor.execute(() -> process(id, filename, contentType, storedFile));
        } catch (RejectedExecutionException e) {
            repository.updateState(id, "failed", "The local ingestion queue is full. Retry in a moment.");
        }
    }

    private void process(String id, String filename, String contentType, Path storedFile) {
        try {
            byte[] content = Files.readAllBytes(storedFile);
            WorkerResult result = worker.post()
                    .uri("/extract")
                    .body(new WorkerRequest(filename, contentType,
                            Base64.getEncoder().encodeToString(content)))
                    .retrieve()
                    .body(WorkerResult.class);
            if (result == null || result.text() == null || result.text().isBlank()) {
                throw new IllegalStateException("No readable text was extracted from this file.");
            }
            repository.saveChunks(id, chunk(result.text()));
        } catch (IOException | RuntimeException e) {
            repository.updateState(id, "failed", conciseMessage(e));
        }
    }

    private List<String> chunk(String text) {
        String normalized = text.replaceAll("\\s+", " ").trim();
        int size = 1200;
        int overlap = 180;
        var result = new java.util.ArrayList<String>();
        for (int start = 0; start < normalized.length(); start += size - overlap) {
            int end = Math.min(start + size, normalized.length());
            result.add(normalized.substring(start, end));
            if (end == normalized.length()) break;
        }
        return result;
    }

    private String safeFilename(String original) {
        if (original == null || original.isBlank()) return "upload";
        String normalized = original.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1)
                .replaceAll("[^A-Za-z0-9._ -]", "_");
    }

    private String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private String safeContentType(String contentType) {
        return contentType == null ? "application/octet-stream" : contentType;
    }

    private String conciseMessage(Exception e) {
        if (e instanceof RestClientResponseException response) {
            try {
                JsonNode error = objectMapper.readTree(response.getResponseBodyAsString()).path("error");
                if (!error.asText().isBlank()) {
                    return error.asText().substring(0, Math.min(error.asText().length(), 900));
                }
            } catch (Exception ignored) {
                return "Document worker returned HTTP " + response.getStatusCode().value() + ".";
            }
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? "Document processing failed." :
                message.substring(0, Math.min(message.length(), 900));
    }

    public record WorkerRequest(
            String filename,
            @JsonProperty("content_type") String contentType,
            @JsonProperty("content_base64") String contentBase64) {
    }

    public record WorkerResult(String text, String extractedBy, List<String> warnings) {
    }
}
