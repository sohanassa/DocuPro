package com.docupro;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:docuprotest;DB_CLOSE_DELAY=-1",
        "spring.ai.openai.base-url=http://127.0.0.1:1234/v1"
})
@AutoConfigureMockMvc
class ApiIntegrationTest {
    @Autowired
    private MockMvc mvc;

    @Test
    void healthAndEmptyKnowledgeBaseAreAvailable() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.model").value("qwen3.5-9b-mlx"));
        mvc.perform(get("/api/documents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void retentionCanBeReadAndUpdated() throws Exception {
        mvc.perform(get("/api/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationRetentionDays").value(30));
        mvc.perform(patch("/api/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationRetentionDays\":90}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationRetentionDays").value(90));
        mvc.perform(patch("/api/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationRetentionDays\":13}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void knowledgeBaseRetrievalSettingsAreValidatedAndPersisted() throws Exception {
        mvc.perform(get("/api/knowledge-base/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retrievalTopK").value(5))
                .andExpect(jsonPath("$.minimumTermMatches").value(1));
        mvc.perform(patch("/api/knowledge-base/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retrievalTopK\":8,\"minimumTermMatches\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retrievalTopK").value(8))
                .andExpect(jsonPath("$.minimumTermMatches").value(2));
        mvc.perform(patch("/api/knowledge-base/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retrievalTopK\":100}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void mcpEndpointOffersKnowledgeBaseTools() throws Exception {
        mvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"jsonrpc":"2.0","id":1,"method":"tools/list"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools[0].name").exists());
        mvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"jsonrpc":"2.0","method":"notifications/initialized"}
                                """))
                .andExpect(status().isAccepted());
    }

    @Test
    void mcpSearchReturnsSourcePassagesWithoutCallingModel() throws Exception {
        mvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{
                                  "name":"search_documents","arguments":{"query":"project budget"}
                                }}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.content[0].text").value("[]"));
    }

    @Test
    void chatRejectsEmptyQuestionWithoutCallingModel() throws Exception {
        mvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Enter a question up to 8,000 characters."));
    }

    @Test
    void uploadRejectsUnsupportedFileTypes() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "malware.exe", "application/octet-stream", new byte[]{1, 2, 3});
        mvc.perform(multipart("/api/documents").file(file))
                .andExpect(status().isUnsupportedMediaType());
    }
}
