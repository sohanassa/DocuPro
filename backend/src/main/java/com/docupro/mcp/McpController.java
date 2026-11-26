package com.docupro.mcp;

import com.docupro.document.DocumentService;
import com.docupro.document.KnowledgeSearchService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class McpController {
    private final DocumentService documents;
    private final KnowledgeSearchService knowledgeSearch;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;

    public McpController(
            DocumentService documents,
            KnowledgeSearchService knowledgeSearch,
            ObjectMapper mapper,
            JdbcTemplate jdbc) {
        this.documents = documents;
        this.knowledgeSearch = knowledgeSearch;
        this.mapper = mapper;
        this.jdbc = jdbc;
    }

    @PostMapping(path = "/mcp", consumes = "application/json", produces = "application/json")
    public ResponseEntity<Map<String, Object>> handle(@RequestBody JsonNode request) {
        JsonNode id = request.has("id") ? request.get("id") : mapper.nullNode();
        String method = request.path("method").asText();
        if (!"2.0".equals(request.path("jsonrpc").asText())) {
            return ResponseEntity.ok(error(id, -32600, "Invalid JSON-RPC request."));
        }
        Object result;
        try {
            result = switch (method) {
                case "initialize" -> Map.of(
                        "protocolVersion", "2024-11-05",
                        "capabilities", Map.of("tools", Map.of()),
                        "serverInfo", Map.of("name", "docupro-knowledge-base", "version", "0.1.0"));
                case "notifications/initialized" -> Map.of();
                case "ping" -> Map.of();
                case "tools/list" -> Map.of("tools", toolDefinitions());
                case "tools/call" -> invokeTool(request.path("params").path("name"),
                        request.path("params").path("arguments"));
                default -> throw new McpException(-32601, "Method not found: " + method);
            };
        } catch (McpException e) {
            return ResponseEntity.ok(error(id, e.code, e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.ok(error(id, -32000, e.getMessage() == null
                    ? "Tool request failed." : e.getMessage()));
        }
        if (method.startsWith("notifications/")) return ResponseEntity.accepted().build();
        return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", id, "result", result));
    }

    private Map<String, Object> error(JsonNode id, int code, String message) {
        return Map.of("jsonrpc", "2.0", "id", id,
                "error", Map.of("code", code, "message", message));
    }

    private List<Map<String, Object>> toolDefinitions() {
        return List.of(
                Map.of("name", "list_documents",
                        "description", "List uploaded documents and ingestion status.",
                        "inputSchema", Map.of("type", "object", "properties", Map.of())),
                Map.of("name", "search_documents",
                        "description", "Search the local knowledge base and return matching source passages.",
                        "inputSchema", Map.of("type", "object",
                                "properties", Map.of("query", Map.of("type", "string")),
                                "required", List.of("query"))),
                Map.of("name", "get_document_status",
                        "description", "Get ingestion status for a document.",
                        "inputSchema", Map.of("type", "object",
                                "properties", Map.of("documentId", Map.of("type", "string")),
                                "required", List.of("documentId"))),
                Map.of("name", "get_knowledge_base_settings",
                        "description", "Read the knowledge base retrieval settings.",
                        "inputSchema", Map.of("type", "object", "properties", Map.of())));
    }

    private Map<String, Object> invokeTool(JsonNode nameNode, JsonNode args) {
        String name = nameNode.asText();
        Object output = switch (name) {
            case "list_documents" -> documents.list();
            case "get_document_status" -> documents.get(required(args, "documentId"));
            case "search_documents" -> knowledgeSearch.search(required(args, "query"));
            case "get_knowledge_base_settings" -> Map.of(
                    "retrievalTopK", readSetting("retrieval_top_k"),
                    "minimumTermMatches", readSetting("minimum_term_matches"));
            default -> throw new McpException(-32602, "Unknown tool: " + name);
        };
        try {
            return Map.of("content", List.of(Map.of("type", "text",
                    "text", mapper.writeValueAsString(output))), "isError", false);
        } catch (Exception e) {
            throw new McpException(-32603, "Could not serialize tool result.");
        }
    }

    private Integer readSetting(String key) {
        return jdbc.queryForObject(
                "SELECT CAST(setting_value AS INTEGER) FROM app_settings WHERE setting_key = ?",
                Integer.class, key);
    }

    private String required(JsonNode args, String key) {
        String value = args.path(key).asText("");
        if (value.isBlank()) throw new McpException(-32602, "Missing required argument: " + key);
        return value;
    }

    private static final class McpException extends ResponseStatusException {
        private final int code;

        private McpException(int code, String message) {
            super(HttpStatus.BAD_REQUEST, message);
            this.code = code;
        }
    }
}
