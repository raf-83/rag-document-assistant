package com.aidocumentvault.backend.storage.service;

import com.aidocumentvault.backend.config.properties.StorageProperties;
import com.aidocumentvault.backend.storage.exception.FileStorageException;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StoragePaths {

    private final StorageProperties storageProperties;

    public Path resolve(String storageKey) {
        Path basePath = Path.of(storageProperties.local().basePath()).toAbsolutePath().normalize();
        Path targetPath = basePath.resolve(storageKey).normalize();

        if (!targetPath.startsWith(basePath)) {
            throw new FileStorageException("Invalid storage path");
        }

        return targetPath;
    }
}
