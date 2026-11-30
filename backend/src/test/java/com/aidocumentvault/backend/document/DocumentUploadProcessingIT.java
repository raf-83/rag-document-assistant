package com.aidocumentvault.backend.document;

import com.aidocumentvault.backend.ai.embedding.EmbeddingClient;
import com.aidocumentvault.backend.ai.embedding.EmbeddingVector;
import com.aidocumentvault.backend.document.dto.UploadDocumentRequest;
import com.aidocumentvault.backend.document.service.DocumentService;
import com.aidocumentvault.backend.security.context.CurrentUserProvider;
import com.aidocumentvault.backend.user.entity.User;
import com.aidocumentvault.backend.user.entity.UserStatus;
import com.aidocumentvault.backend.user.repository.UserRepository;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

@Testcontainers
@SpringBootTest(properties = {
    "app.security.jwt.secret=YWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWE=",
    "app.ai.openai.api-key=unused",
    "app.ai.hybrid-search.rrf-k=60", "app.ai.hybrid-search.semantic-weight=0.6",
    "app.ai.hybrid-search.keyword-weight=0.4", "app.ai.hybrid-search.candidate-multiplier=3",
    "app.ai.hybrid-search.max-candidate-limit=150", "app.ai.hybrid-search.max-chunks-per-document=3",
    "app.ai.hybrid-search.max-document-bonus-share=0.15",
    "app.storage.allowed-extensions=pdf", "app.storage.allowed-mime-types=application/pdf",
    "app.storage.max-file-size-bytes=1048576", "app.storage.max-pdf-pages=10",
    "app.processing.chunking.max-chunk-chars=1800", "app.processing.chunking.overlap-chars=250",
    "app.processing.chunking.min-chunk-chars=300", "app.processing.chunking.strategy=PARAGRAPH_AWARE_V1"
})
class DocumentUploadProcessingIT {

    @Container @ServiceConnection
    static PostgreSQLContainer db = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:0.8.6-pg18").asCompatibleSubstituteFor("postgres"));
    @TempDir static Path storage;

    @DynamicPropertySource
    static void storagePath(DynamicPropertyRegistry registry) {
        registry.add("app.storage.local.base-path", storage::toString);
    }

    @Autowired DocumentService documents;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate sql;
    @MockitoBean CurrentUserProvider currentUser;
    @MockitoBean EmbeddingClient embeddings;

    @Test
    void uploadCommitsFileAndCompletesLocalProcessingWithoutWorker() throws Exception {
        // GIVEN
        var owner = users.save(new User("upload@example.com", "Upload", "Test", "unused", UserStatus.ACTIVE));
        when(currentUser.getCurrentUserId()).thenReturn(owner.getId());
        when(embeddings.embed(anyList())).thenReturn(List.of(new EmbeddingVector(new float[1536])));
        var type = sql.queryForObject("select id from document_types where code='OTHER'", UUID.class);
        var bytes = new ByteArrayOutputStream();
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.showText("Uploaded content for extraction.");
                stream.endText();
            }
            pdf.save(bytes);
        }
        var file = new MockMultipartFile("file", "upload.pdf", "application/pdf", bytes.toByteArray());

        // WHEN
        var uploaded = documents.uploadDocument(file, new UploadDocumentRequest("Upload test", type));

        // THEN
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
            assertThat(sql.queryForObject("""
                    select count(*) from document_chunk_embeddings e
                    join document_chunks c on c.id=e.document_chunk_id
                    join document_contents t on t.id=c.document_content_id
                    join documents d on d.id=t.document_id
                    where d.id=? and d.status='READY'
                    """, Integer.class, uploaded.getId())).isOne());
        assertThat(sql.queryForObject("select count(*) from document_processing_jobs", Integer.class)).isZero();
        String key = sql.queryForObject("select storage_key from stored_files", String.class);
        assertThat(storage.resolve(key)).hasBinaryContent(bytes.toByteArray());
    }
}
