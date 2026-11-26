package com.docupro.document;

import java.time.Instant;

public record DocumentRecord(
        String id,
        String filename,
        String contentType,
        long sizeBytes,
        String status,
        String errorMessage,
        Instant createdAt) {
}
