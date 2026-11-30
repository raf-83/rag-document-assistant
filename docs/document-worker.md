# Document processing before RabbitMQ

The Maven reactor at the repository root produces two executable Java 25 / Spring Boot jars. Both depend on the plain `processing` jar. The existing Java package names are retained so JPA mappings, Spring scanning and API callers keep working.

| Module | Responsibilities |
| --- | --- |
| backend | HTTP API, JWT, upload validation and writes, ownership checks, search, chat, local Spring event listeners and Flyway migrations |
| processing | Document, file and owner mappings, repositories, job model and v1 request, storage-key resolution, PDFBox extraction, JPEG/PNG Tesseract OCR, sanitization, chunk persistence and batched embeddings |
| worker | Independent Boot entry point, job validation and synchronous orchestration, internal Actuator probes |

After upload the backend still starts processing through its after-commit listener. Content-ready and chunks-ready listeners advance the local pipeline. Upload creates no job. Document status reaches READY after chunking and individual chunks retain their separate embedding status. A worker starts idle. It only opens a database connection, validates its mappings and serves health probes.

## Entry point for the future listener

Call `com.aidocumentvault.worker.DocumentJobProcessor.process(DocumentProcessingRequested request)` outside a transaction. The v1 contract carries event type, schema version, job, document and correlation UUIDs. The processor locks the named job, checks the document and correlation IDs, derives its owner from PostgreSQL and commits PENDING → RUNNING. It releases the lock before file I/O and embedding calls. It then invokes the three shared stages directly. Only the backend registers listeners for stage events. Successful embedding completion permits SUCCEEDED. Processing failures mark the job FAILED and propagate to the caller. A repeated call on a running or terminal job fails before processing. An abrupt process exit can leave RUNNING behind.

The next course covers upload/job/outbox atomicity, message publication and confirms, broker topology, listener delivery and ACK/NACK, duplicate handling, interrupted jobs, retries and DLQ. Those features await implementation.

## Build and verification

From the repository root, use JDK 25 and Docker for integration tests. Tests replace the embeddings client or use a local test server. Surefire runs `*Test`, Failsafe runs `*IT`.

```powershell
.\backend\mvnw.cmd -f pom.xml test
.\backend\mvnw.cmd -f pom.xml -DskipUnitTests=true verify
.\backend\mvnw.cmd -f pom.xml clean verify
.\backend\mvnw.cmd -f pom.xml -pl backend -am package
.\backend\mvnw.cmd -f pom.xml -pl worker -am package
```

```bash
sh backend/mvnw -f pom.xml test
sh backend/mvnw -f pom.xml -DskipUnitTests=true verify
sh backend/mvnw -f pom.xml clean verify
sh backend/mvnw -f pom.xml -pl backend -am package
sh backend/mvnw -f pom.xml -pl worker -am package
```

Backend owns `backend/src/main/resources/db/migration`. On a new database, start the backend once to apply Flyway through V15 or later. The worker validates JPA mappings on startup against the same schema. Its integration tests load the backend migration directory as a test-only resource. Production worker jars carry no migrations.

## Run from source or Compose

For a native process, configure the backend as described in [local development](local-development.md). For the worker set `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `APP_STORAGE_LOCAL_BASE_PATH`, `APP_OCR_TESSERACT_DATA_PATH` and `APP_AI_OPENAI_API_KEY`. For idle local verification a nonsecret placeholder key suffices. Both processes need the same storage root and processing settings. A storage key such as `documents/<uuid>.pdf` resolves relative to that root. Native image OCR needs Tesseract 5 and the selected language data. The images include English and Polish. Text PDFs use PDFBox.

After packaging, these commands work in PowerShell and Linux, each in its own terminal.

```text
java -jar backend/target/backend-0.0.1-SNAPSHOT.jar
java -jar worker/target/worker-0.0.1-SNAPSHOT.jar
```

Prepare the root environment and external configuration as in [local development](local-development.md). Both images use the repository root build context. Compose mounts the same host directories at `/config` and `/data/documents`. The worker mounts document storage read-only. On a fresh database wait for the backend health endpoint before starting the worker.

```text
docker compose up -d --build postgres backend
docker compose --profile worker up -d --build worker
docker compose --profile worker ps worker
docker compose exec worker curl -fsS http://localhost:8081/actuator/health/readiness
```

To start the worker alone against an already migrated Compose database, in the same directory and Compose project, use the standalone file. It needs only DB_PASSWORD, OPENAI_API_KEY, STORAGE_DIR and CONFIG_DIR. The database must be reachable as `postgres` on the project network.

```text
docker compose -f compose.worker.yaml up -d --build worker
```

Port 8081 is internal to the worker container. Liveness reports process health and readiness includes database connectivity. Neither Compose nor Kubernetes creates a public worker port or business endpoint.

## Kubernetes and CI

Render with `kubectl kustomize infra/k8s`. The worker Deployment defaults to zero replicas. For local use, select matching backend and worker images by verified SHA or release tag, wait for backend migrations, then scale the worker to one replica. Both mount the `backend-storage` ReadWriteOnce PVC at the same path. Use the documented single-node local cluster. On multiple nodes the pods must share a node or use storage with multi-node access. Use the same UID/GID and ensure the mounted directory is writable by backend UID 10001 and readable by the worker.

```text
kubectl -n rag-document-assistant scale deployment/worker --replicas=1
kubectl -n rag-document-assistant rollout status deployment/worker
```

The base backend image pinned to release 0.1.0 predates V15. Select a matching current backend before enabling the worker. The release script selects versioned images for a tagged deployment. Pull requests build three images without pushing. For eligible main pushes and release tags, the image workflow calls the test workflow on that revision and waits for success before publishing to GHCR.
