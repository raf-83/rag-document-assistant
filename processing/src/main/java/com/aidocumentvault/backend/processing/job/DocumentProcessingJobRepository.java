package com.aidocumentvault.backend.processing.job;

import java.util.UUID;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentProcessingJobRepository extends JpaRepository<DocumentProcessingJob, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<DocumentProcessingJob> findLockedById(UUID id);
}
