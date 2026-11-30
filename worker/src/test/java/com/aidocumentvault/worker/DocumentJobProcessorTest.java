package com.aidocumentvault.worker;

import com.aidocumentvault.backend.ai.embedding.service.EmbeddingGenerationService;
import com.aidocumentvault.backend.processing.chunking.service.DocumentChunkingService;
import com.aidocumentvault.backend.processing.job.DocumentProcessingJobRepository;
import com.aidocumentvault.backend.processing.message.DocumentProcessingRequested;
import com.aidocumentvault.backend.processing.service.DocumentProcessingService;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DocumentJobProcessorTest {

    @Test
    void unknownJobNeverStartsProcessing() {
        // GIVEN
        var jobs = mock(DocumentProcessingJobRepository.class);
        var extraction = mock(DocumentProcessingService.class);
        var chunks = mock(DocumentChunkingService.class);
        var embeddings = mock(EmbeddingGenerationService.class);
        var transactions = new TransactionTemplate(mock(PlatformTransactionManager.class));
        var processor = new DocumentJobProcessor(jobs, transactions, extraction, chunks, embeddings);
        var request = DocumentProcessingRequested.create(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        // WHEN
        var failure = org.assertj.core.api.Assertions.catchThrowable(() -> processor.process(request));

        // THEN
        assertThat(failure).isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(extraction, chunks, embeddings);
    }
}
