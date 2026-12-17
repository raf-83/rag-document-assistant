# Local development

This guide starts RAG Document Assistant on a new workstation without committing credentials. It covers source development, Docker Compose, and a local Kubernetes cluster.

## Prerequisites

Install the tools required by the path you intend to use:

| Tool | Source development | Docker Compose | Kubernetes |
| --- | ---: | ---: | ---: |
| Git | Required | Required | Required |
| Java 25 | Backend only | No | No |
| Docker with Compose | Recommended for PostgreSQL and tests | Required | Required for Docker Desktop; cluster-dependent otherwise |
| Node.js 24 and npm | Frontend only | No | No |
| Tesseract 5 with English/Polish data | OCR in a source-run backend | Included in image | Included in image |
| `kubectl` and a local cluster | No | No | Required |
| PowerShell 7 or Windows PowerShell | Optional | Optional | Required by secret-sync scripts |

The backend Maven Wrapper downloads Maven 3.9.14 automatically. A separate Maven installation is not required.

## Clone the repository

```bash
git clone https://github.com/raf-83/rag-document-assistant.git
cd rag-document-assistant
git switch main
```

Release `v0.1.0` is available from the [GitHub release page](https://github.com/raf-83/rag-document-assistant/releases/tag/v0.1.0). Use the branch appropriate for development; do not move or overwrite an existing release tag.

## Runtime configuration

### Secrets

Never add real credentials to a tracked file. Root `.env` and `infra/k8s/backend-secret.env` are ignored; only their empty examples are committed.

Copy the Compose template:

```bash
cp .env.example .env
```

Set these values locally:

```dotenv
DB_PASSWORD=<strong-local-database-password>
OPENAI_API_KEY=<your-openai-api-key>
JWT_SECRET=<base64-encoded-random-secret>
CONFIG_DIR=<absolute-path-to-an-external-config-directory>
STORAGE_DIR=<absolute-path-to-an-external-document-storage-directory>
RABBITMQ_USER_DV=<rabbitmq-username>
RABBITMQ_PASSWORD_DV=<strong-rabbitmq-password>
RABBITMQ_CLUSTER_COOKIE=<random-cluster-cookie>
RABBITMQ_BACKEND_USER=docvault-backend
RABBITMQ_BACKEND_PASSWORD=<unique-backend-password>
RABBITMQ_WORKER_USER=docvault-worker
RABBITMQ_WORKER_PASSWORD=<unique-worker-password>
```

`JWT_SECRET` must decode from Base64. One way to generate 32 random bytes is:

```bash
openssl rand -base64 32
```

Do not paste the generated value into terminal history, documentation, screenshots, or issue reports.

### Non-sensitive backend configuration

Create the directories named by `CONFIG_DIR` and `STORAGE_DIR`. In the external configuration directory, create `application-local.yaml`:

```yaml
app:
  security:
    jwt:
      access-token-expiration-seconds: 900
    refresh-token:
      expiration-seconds: 604800
    email-verification-token:
      expiration-seconds: 86400
    password-reset-token:
      expiration-seconds: 3600

  storage:
    max-file-size-bytes: 10485760
    allowed-extensions: [pdf, jpg, jpeg, png]
    allowed-mime-types: [application/pdf, image/jpeg, image/png]
    max-pdf-pages: 50

  ocr:
    tesseract:
      language: pol+eng

  processing:
    chunking:
      max-chunk-chars: 1800
      overlap-chars: 250
      min-chunk-chars: 300
      strategy: PARAGRAPH_AWARE_V1

  ai:
    hybrid-search:
      rrf-k: 60
      semantic-weight: 0.60
      keyword-weight: 0.40
      candidate-multiplier: 3
      max-candidate-limit: 150
      max-chunks-per-document: 3
      max-document-bonus-share: 0.15
```

Compose supplies database settings, secrets, storage location, and the container's Tesseract data path through environment variables. The application classes provide defaults for the OpenAI base URL, timeout, embedding model/dimensions/batch size, chat model, output limit, and RAG context limits.

## Backend from source

### Start PostgreSQL

After preparing root `.env`, start only the database:

```bash
docker compose up -d postgres
docker compose ps postgres
```

PostgreSQL is available to the host on `127.0.0.1:5433`.

### Configure the process

Set environment variables in the shell that will run the backend. The following PowerShell example uses placeholders and a repository-adjacent runtime directory:

```powershell
$env:DB_URL = "jdbc:postgresql://localhost:5433/ai_document_vault"
$env:DB_USERNAME = "postgres"
$env:DB_PASSWORD = "<same-value-as-root-dotenv>"
$env:APP_SECURITY_JWT_SECRET = "<base64-encoded-random-secret>"
$env:APP_AI_OPENAI_API_KEY = "<your-openai-api-key>"
$env:APP_STORAGE_LOCAL_BASE_PATH = "<absolute-document-storage-path>"
$env:APP_OCR_TESSERACT_DATA_PATH = "<absolute-path-to-tessdata>"
$env:APP_OCR_TESSERACT_LANGUAGE = "pol+eng"
$env:SPRING_CONFIG_ADDITIONAL_LOCATION = "file:<absolute-config-directory>/"
$env:SPRING_PROFILES_ACTIVE = "local"
```

Use the platform-correct `tessdata` path. The container image uses `/usr/share/tesseract-ocr/5/tessdata`; a native installation may differ.

### Test and run

From `backend`:

```powershell
# Unit tests
.\mvnw.cmd -f ../pom.xml test

# Integration tests only
.\mvnw.cmd -f ../pom.xml -DskipUnitTests=true verify

# Full backend verification
.\mvnw.cmd -f ../pom.xml verify

java -jar target/backend-0.0.1-SNAPSHOT.jar
```

On Unix-like systems:

```bash
# Unit tests
./mvnw -f ../pom.xml test

# Integration tests only
./mvnw -f ../pom.xml -DskipUnitTests=true verify

# Full backend verification
./mvnw -f ../pom.xml verify

java -jar target/backend-0.0.1-SNAPSHOT.jar
```

The API listens on `http://localhost:8080`. Check it with:

```bash
curl http://localhost:8080/api/health
```

Integration tests use Testcontainers with PostgreSQL/pgvector and real Flyway
migrations, so keep Docker running for the integration-only and full verification
commands. Unit tests do not require Docker.

## Frontend from source

Copy the frontend environment example:

```bash
cd frontend
cp .env.example .env.local
npm ci
npm run dev
```

`.env.local` should contain:

```dotenv
BACKEND_API_URL=http://localhost:8080
```

Open `http://localhost:3000`. Browser calls go through the Next.js BFF, which contacts the backend URL server-side.

Before submitting frontend changes, run:

```bash
npm run lint
npm run typecheck
npm run build
```

## Full stack with Docker Compose

Complete [local RabbitMQ setup](#local-rabbitmq) including certificates and provisioning first. With `.env`, `application-local.yaml`, and both external directories prepared:

```bash
docker compose config --quiet
docker compose up --build
```

Endpoints:

- frontend: `http://localhost:3001`;
- backend: `http://localhost:8080`;
- PostgreSQL: `127.0.0.1:5433`.

Useful lifecycle commands:

```bash
docker compose ps
docker compose logs -f backend
docker compose logs -f frontend
docker compose down
```

`docker compose down` keeps the named PostgreSQL volume. Adding `--volumes` deletes local database data and should only be used intentionally.

## Local Kubernetes

The checked-in manifests deploy release `0.1.0` from public GHCR packages into a local cluster. They create ClusterIP services and no Ingress, so they do not expose public hosting.

The image contains English and Polish Tesseract data, but the checked-in Kubernetes ConfigMap does not set `APP_OCR_TESSERACT_LANGUAGE`. PDF extraction is configured as shipped. Treat JPEG/PNG OCR as requiring a future manifest update that supplies a language such as `pol+eng`; do not rely on an imperative one-off override as production configuration.

### Select and verify a cluster

```powershell
kubectl config get-contexts
kubectl config current-context
kubectl version --client
```

Verify the context carefully before synchronizing Secrets or applying manifests.

### Prepare the namespace and Secrets

```powershell
kubectl create namespace rag-document-assistant
Copy-Item .infrak8sackend-secret.env.example .infrak8sackend-secret.env
```

Fill the ignored `backend-secret.env` with:

```dotenv
SPRING_DATASOURCE_PASSWORD=<strong-local-database-password>
APP_AI_OPENAI_API_KEY=<your-openai-api-key>
APP_SECURITY_JWT_SECRET=<base64-encoded-random-secret>
```

Synchronize both Secret objects:

```powershell
.infrak8sscriptssync-backend-secret.ps1 -Namespace rag-document-assistant
.infrak8sscriptssync-postgres-secret.ps1 -Namespace rag-document-assistant
```

Each script displays the exact operation, selected context, namespace, and Secret name, then asks `(y/n)`. Only `y` or `Y` proceeds; Enter, `n`/`N`, or any other input cancels. Secret values are neither displayed nor written to a generated file.

### Apply and observe

```powershell
kubectl apply -k .infrak8s -n rag-document-assistant
kubectl get pods -n rag-document-assistant
kubectl rollout status deployment/postgres -n rag-document-assistant --timeout=180s
kubectl rollout status deployment/backend -n rag-document-assistant --timeout=180s
kubectl rollout status deployment/frontend -n rag-document-assistant --timeout=180s
```

Expose the frontend to the current workstation:

```powershell
kubectl port-forward -n rag-document-assistant service/frontend 13000:3000
```

Open `http://localhost:13000`. Stop the port-forward with Ctrl+C.

See [Kubernetes deployment](../infra/k8s/README.md) and [Secret management](../infra/k8s/SECRETS.md) for operational details.

## Email delivery limitation

`AuthMailServiceImpl` does not send email in `v0.1.0`. It logs the user ID and email address, but never the raw token, and contains a pending mail-provider integration. Registration therefore creates a `PENDING_VERIFICATION` account, but the verification link is not delivered by the application.

For a controlled local demonstration only, an operator may activate a known test account directly in the local database:

```bash
docker compose exec postgres psql -U postgres -d ai_document_vault -c "UPDATE users SET status = 'ACTIVE', email_verified_at = NOW() WHERE email = 'demo@example.invalid' AND status = 'PENDING_VERIFICATION';"
```

Replace the example address with the exact local test account. This is a demonstration workaround, not a production verification design. A production deployment must integrate a mail provider, deliver single-use verification links, preserve expiry and revocation rules, and retain appropriate audit and abuse controls.

Password-reset emails have the same delivery limitation.

## Troubleshooting

### Backend fails during configuration binding

- Confirm that every secret is non-empty and the JWT secret is valid Base64.
- Confirm `SPRING_CONFIG_ADDITIONAL_LOCATION` ends in `/` and points to the directory containing `application-local.yaml`.
- Compare non-sensitive settings with `infra/k8s/backend-configmap.yaml`.
- Check that the configured storage directory exists and is writable.

### Database or Flyway errors

```bash
docker compose ps postgres
docker compose logs postgres
```

Confirm the backend and PostgreSQL use the same password and the JDBC URL points to port 5433 for a host process or to `postgres:5432` inside Compose/Kubernetes. Do not manually edit a migrated schema; inspect Flyway history and correct configuration first.

### OCR errors

- Verify `tesseract --version`.
- Verify the configured `tessdata` directory exists.
- Verify English and Polish language data are installed if using `pol+eng`.
- Check backend logs for the extraction method and failure state; do not upload sensitive documents to public issue trackers.

### Document remains in processing

Inspect backend logs for the document ID and the latest state. Processing uses in-process asynchronous events, so a process restart can interrupt work. There is no durable queue or automatic recovery worker in this release.

### Semantic search returns fewer results

The document can be `READY` before all chunk embeddings are `READY`. Inspect logs for OpenAI or embedding failures. Keyword results may still be available. Confirm the API key and outbound network access without printing the key.

### Kubernetes pods do not become ready

```powershell
kubectl get pods -n rag-document-assistant
kubectl describe pod -n rag-document-assistant <pod-name>
kubectl logs -n rag-document-assistant deployment/backend
kubectl get events -n rag-document-assistant --sort-by=.lastTimestamp
```

Check image access, PVC binding, Secret existence, and health probes. Read Secret key names with metadata commands if necessary, but never decode or print values during routine diagnosis.

### A changed Secret appears ignored

Environment variables are read when a container starts. Restart the affected deployment after an intentional Secret update:

```powershell
kubectl rollout restart deployment/backend -n rag-document-assistant
kubectl rollout status deployment/backend -n rag-document-assistant --timeout=180s
```

Changing the Kubernetes Secret does not change the password already stored for the PostgreSQL database user.


## Local RabbitMQ

RabbitMQ runs as a three-node Docker Compose cluster.

### Cluster configuration

| Node | AMQP port | Management port | Volume |
| --- | --- | --- | --- |
| rabbitmq | 5672 | 15672 | rabbitmq_data |
| rabbitmq2 | 5673 | 15673 | rabbitmq2_data |
| rabbitmq3 | 5674 | 15674 | rabbitmq3_data |

All published ports are bound to the host loopback interface.

Peer discovery is configured in:
`infra/rabbitmq/cluster.conf`.

### Topology and access

The three brokers share vhost `docvault-dev`. Each durable direct exchange
routes by exact key to a durable resource with one replica on each node.

| Exchange | Routing key | Destination | Type |
| --- | --- | --- | --- |
| `documents.processing.commands` | `document.process` | `documents.processing.jobs` | Quorum Queue |
| `documents.processing.events` | `document.event` | `documents.processing.history` | Stream |

The worker acknowledges jobs after processing. Stream readers can replay
events after ACK by selecting an offset. Policy `document-history-retention`
sets `max-age` to `30D` on the history stream only. Retention operates on
segments, so expiry is not a precise per-message deadline.

- The bootstrap administrator manages the cluster and provisions the vhost.
- `docvault-backend` can only publish to the commands exchange.
- `docvault-worker` can consume jobs and publish to the events exchange.
- Neither application account has management tags, configure permissions or
  history read access. Clients must use the provisioned resources.

Keep document content, credentials and secrets out of messages. Use identifiers
and processing metadata. The broker does not validate payload content.

### Environment variables

Use the RabbitMQ entries in the root `.env` shown above. Choose three distinct
usernames and independent passwords. Preserve the shared random Erlang cookie
across restarts. The default credentials initialize a new broker database.
Editing them later does not change the stored administrator password.
Provisioning reads the resolved Compose environment and updates the two
application accounts, including their passwords. Reserve these names for
DocVault because users are cluster-wide. Avoid printing the resolved environment.

### Management TLS

Before first startup, use OpenSSL and PowerShell from the repository root.
Skip generation for an existing installation. Keep the CA key private and
restrict local file access. Only the server directory is mounted read-only
into each broker. All generated files belong under the ignored `tls/` directory.

```powershell
Push-Location infra/rabbitmq
try {
    if (Test-Path tls) { throw 'Inspect existing TLS material before continuing.' }
    New-Item -ItemType Directory -Path tls/ca,tls/server
    openssl req -new -x509 -newkey rsa:3072 -days 3650 -sha256 -config ca.cnf -keyout tls/ca/ca.key -out tls/ca/ca.crt
    openssl req -new -newkey rsa:3072 -nodes -config server.cnf -keyout tls/server/server.key -out tls/server/server.csr
    openssl x509 -req -in tls/server/server.csr -CA tls/ca/ca.crt -CAkey tls/ca/ca.key -CAcreateserial -days 365 -sha256 -extfile server.cnf -extensions server_cert -out tls/server/server.crt
    Copy-Item tls/ca/ca.crt tls/server/ca.crt
    openssl verify -CAfile tls/ca/ca.crt -verify_ip 127.0.0.1 tls/server/server.crt
    openssl x509 -in tls/ca/ca.crt -outform DER -out tls/ca/ca.cer
} finally {
    Pop-Location
}
```

Choose a passphrase when OpenSSL prompts for the CA key. Stop on any error.
Expect `server.crt: OK`. On Windows, trust only the CA you just created.
This grants it authority to sign certificates trusted by your current user.
Remove it from that trust store when retiring the environment.

```powershell
Import-Certificate -FilePath infra/rabbitmq/tls/ca/ca.cer -CertStoreLocation Cert:\CurrentUser\Root
```

On other systems install the public CA in the trust store used by PowerShell
and your browser. The Management UI and API use TLS 1.2 or 1.3 on container
port 15671. Open https://127.0.0.1:15672, https://127.0.0.1:15673 or
https://127.0.0.1:15674. AMQP on 5672–5674 and inter-node traffic remain
unencrypted. Use this setup only on a trusted local machine and Docker network.

### First startup and provisioning

```powershell
docker compose config --quiet
docker compose up -d --wait rabbitmq
docker compose up -d --wait rabbitmq2
docker compose up -d --wait rabbitmq3
docker compose exec rabbitmq rabbitmqctl cluster_status
./infra/rabbitmq/provision.ps1
```

Expect three running nodes without alarms or partitions. The script checks
`GET /api/nodes` over HTTPS before importing `infra/rabbitmq/definitions.json`
and setting permissions. Repeat the last command to reapply the same topology.
Import does not purge messages or remove obsolete resources. Use
`-CheckOnly` to check credentials and running nodes without writing.

### Rolling restart

Start with all replicas online. Recreate one broker at a time for Compose
changes. Use `docker compose restart rabbitmq` instead for a simple restart.

```powershell
docker compose up -d --no-deps --force-recreate --wait rabbitmq
docker compose exec rabbitmq rabbitmqctl cluster_status
docker compose exec rabbitmq rabbitmqctl list_queues -p docvault-dev name type members online policy
```

Wait until all three nodes are running, alarms and partitions are clear and
both resources show three online members. Repeat for `rabbitmq2` and then
`rabbitmq3`, changing the service in the first command. Keep named volumes.
Three replicas tolerate one broker failure. All nodes share one physical host.

### Verification and troubleshooting

```powershell
./scripts/tests/compose-validation-regression.ps1
./scripts/tests/rabbitmq-topology.ps1
```

Compose regression uses placeholders and expects two invalid configurations
to fail. The topology test needs a provisioned cluster, Docker and network
access for the disposable Python image and Pika. It reads development
bindings, replica state, retention and permissions. It provisions an isolated
`adv17-<uuid>` vhost with equivalent roles, publishes synthetic messages,
reapplies provisioning, checks consumption, ACK and replay with a dedicated
reader, then removes only its test vhost and users. Expected denials report
`PASS: denied` for AMQP 403. Any unexpected result fails the script.

- For certificate errors check the CA trust store, expiry, SAN and mounted
  filenames. Keep certificate validation enabled.
- For HTTP 401 check the original administrator credentials and shell
  overrides. For unexpected AMQP 403 check the vhost, role and exchange.
- For missing replicas check the cookie, cluster status and broker health.
  Wait for synchronization before restarting another node. Reimporting
  definitions does not repair existing replica membership.
- For declaration conflicts inspect the existing queue type and arguments
  before planning a migration. Preserve messages and volumes.
- After an interrupted test inspect the printed temporary vhost and its
  matching backend, worker and reader accounts before cleanup.
