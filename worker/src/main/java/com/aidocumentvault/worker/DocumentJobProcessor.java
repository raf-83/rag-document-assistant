package com.aidocumentvault.worker;

import com.aidocumentvault.backend.ai.embedding.service.EmbeddingGenerationService;
import com.aidocumentvault.backend.processing.chunking.service.DocumentChunkingService;
import com.aidocumentvault.backend.processing.job.DocumentProcessingJobRepository;
import com.aidocumentvault.backend.processing.message.DocumentProcessingRequested;
import com.aidocumentvault.backend.processing.service.DocumentProcessingService;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DocumentJobProcessor {

    private final DocumentProcessingJobRepository jobs;
    private final TransactionTemplate transactions;
    private final DocumentProcessingService extraction;
    private final DocumentChunkingService chunking;
    private final EmbeddingGenerationService embeddings;

    public DocumentJobProcessor(DocumentProcessingJobRepository jobs, TransactionTemplate transactions,
            DocumentProcessingService extraction, DocumentChunkingService chunking,
            EmbeddingGenerationService embeddings) {
        this.jobs = jobs;
        this.transactions = transactions;
        this.extraction = extraction;
        this.chunking = chunking;
        this.embeddings = embeddings;
    }

    @Transactional(propagation = Propagation.NEVER)
    public void process(DocumentProcessingRequested request) {
        UUID ownerId = transactions.execute(status -> {
            var job = jobs.findLockedById(request.jobId()).orElseThrow();
            var document = job.getDocument();
            if (!document.getId().equals(request.documentId())
                    || !job.getCorrelationId().equals(request.correlationId())) {
                throw new IllegalArgumentException("Request identifiers do not match the stored job");
            }
            job.start();
            return document.getOwner().getId();
        });

        UUID documentId = request.documentId();
        try {
            var content = extraction.processDocument(documentId, ownerId)
                    .orElseThrow(() -> new IllegalStateException("Text extraction failed"));
            if (!chunking.chunkDocumentContent(documentId, content.getId(), ownerId)) {
                throw new IllegalStateException("Chunking failed");
            }
            if (!embeddings.generateEmbeddingsForDocumentContent(documentId, content.getId(), ownerId)) {
                throw new IllegalStateException("Embedding generation failed");
            }
        } catch (RuntimeException failure) {
            transactions.executeWithoutResult(status -> jobs.findById(request.jobId()).orElseThrow().fail());
            throw failure;
        }
        transactions.executeWithoutResult(status -> jobs.findById(request.jobId()).orElseThrow().succeed());
    }
}
