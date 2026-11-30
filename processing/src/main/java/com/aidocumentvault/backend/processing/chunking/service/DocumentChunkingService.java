package com.aidocumentvault.backend.processing.chunking.service;

import java.util.UUID;

public interface DocumentChunkingService {

    boolean chunkDocumentContent(UUID documentId, UUID documentContentId, UUID userId);
}
