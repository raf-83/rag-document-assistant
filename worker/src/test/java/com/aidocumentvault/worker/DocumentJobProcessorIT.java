package com.aidocumentvault.worker;

import com.aidocumentvault.backend.ai.embedding.EmbeddingClient;
import com.aidocumentvault.backend.ai.embedding.EmbeddingVector;
import com.aidocumentvault.backend.document.entity.Document;
import com.aidocumentvault.backend.document.entity.DocumentType;
import com.aidocumentvault.backend.processing.job.DocumentProcessingJob;
import com.aidocumentvault.backend.processing.job.DocumentProcessingJobRepository;
import com.aidocumentvault.backend.processing.job.DocumentProcessingJobStatus;
import com.aidocumentvault.backend.processing.message.DocumentProcessingRequested;
import com.aidocumentvault.backend.storage.entity.StorageProvider;
import com.aidocumentvault.backend.storage.entity.StoredFile;
import com.aidocumentvault.backend.user.entity.User;
import com.aidocumentvault.backend.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
@SpringBootTest(properties = "app.ai.openai.api-key=test-only")
class DocumentJobProcessorIT {

    @TempDir static Path storage;
    @Container static PostgreSQLContainer db = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:0.8.6-pg18").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()).load().migrate();
        registry.add("spring.datasource.url", db::getJdbcUrl);
        registry.add("spring.datasource.username", db::getUsername);
        registry.add("spring.datasource.password", db::getPassword);
        registry.add("app.storage.local.base-path", storage::toString);
    }

    @Autowired DocumentJobProcessor processor;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transactions;
    @Autowired DocumentProcessingJobRepository jobs;
    @Autowired JdbcTemplate sql;
    @MockitoBean EmbeddingClient embeddings;

    @Test
    void processesOnlyTheNamedJobAndPersistsAllStages() throws Exception {
        // GIVEN
        var requested = createJob();
        var untouched = createJob();
        verifyNoInteractions(embeddings);
        when(embeddings.embed(anyList())).thenReturn(java.util.List.of(new EmbeddingVector(new float[1536])));

        // WHEN
        processor.process(requested);

        // THEN
        assertThat(status(requested)).isEqualTo(DocumentProcessingJobStatus.SUCCEEDED);
        assertThat(status(untouched)).isEqualTo(DocumentProcessingJobStatus.PENDING);
        assertThat(sql.queryForObject("select status from documents where id = ?", String.class,
                requested.documentId())).isEqualTo("READY");
        assertThat(sql.queryForObject("select count(*) from document_chunk_embeddings e join document_chunks c " +
                "on e.document_chunk_id=c.id join document_contents t on t.id=c.document_content_id where t.document_id=?",
                Integer.class, requested.documentId())).isOne();
    }

    @Test
    void rejectsMismatchedDocumentBeforeClaim() throws Exception {
        // GIVEN
        var request = createJob();
        var mismatch = DocumentProcessingRequested.create(request.jobId(), UUID.randomUUID(), request.correlationId());

        // WHEN
        var failure = catchThrowable(() -> processor.process(mismatch));

        // THEN
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
        assertThat(status(request)).isEqualTo(DocumentProcessingJobStatus.PENDING);
        verifyNoInteractions(embeddings);
    }

    @Test
    void recordsEmbeddingFailureEvenWhenChunksAreReady() throws Exception {
        // GIVEN
        var request = createJob();
        when(embeddings.embed(anyList())).thenThrow(new IllegalStateException("embedding test failure"));

        // WHEN
        var failure = catchThrowable(() -> processor.process(request));

        // THEN
        assertThat(failure).isInstanceOf(IllegalStateException.class);
        assertThat(status(request)).isEqualTo(DocumentProcessingJobStatus.FAILED);
    }

    private DocumentProcessingJobStatus status(DocumentProcessingRequested request) {
        return jobs.findById(request.jobId()).orElseThrow().getStatus();
    }

    private DocumentProcessingRequested createJob() throws Exception {
        String key = "documents/" + UUID.randomUUID() + ".pdf";
        Path path = storage.resolve(key);
        Files.createDirectories(path.getParent());
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.showText("Test document for the extracted worker.");
                stream.endText();
            }
            pdf.save(path.toFile());
        }
        long size = Files.size(path);
        return transactions.execute(tx -> {
            var owner = new User(UUID.randomUUID() + "@example.com", "Worker", "Test", "unused", UserStatus.ACTIVE);
            entities.persist(owner);
            var type = entities.createQuery("from DocumentType where code='OTHER'", DocumentType.class).getSingleResult();
            var file = new StoredFile("sample.pdf", key, "sample.pdf", "application/pdf", "pdf", size,
                    "fixture", StorageProvider.LOCAL_PRIVATE);
            var document = new Document("Worker test", owner, type, file);
            entities.persist(document);
            var job = jobs.save(new DocumentProcessingJob(document, UUID.randomUUID()));
            return DocumentProcessingRequested.create(job.getId(), document.getId(), job.getCorrelationId());
        });
    }
}
