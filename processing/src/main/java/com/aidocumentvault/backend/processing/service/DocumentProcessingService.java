package com.aidocumentvault.backend.processing.service;

import java.util.UUID;
import java.util.Optional;
import com.aidocumentvault.backend.document.entity.DocumentContent;

public interface DocumentProcessingService {

    Optional<DocumentContent> processDocument(UUID documentId, UUID userId);
}
