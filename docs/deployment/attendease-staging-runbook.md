# AttendEase — Staging Deployment Runbook

> **Status:** Preparation package only. Do **not** execute against the existing local `attendance_db` or treat this document as authorization to deploy. Replace every `<PLACEHOLDER>` with environment-specific values stored outside Git.

---

## 1. Architecture, Versions, and Network Boundaries

### Confirmed from current repository source
| Component | Verified Stack / Version | Default Port | Source Verification |
|---|---|---|---|
| **Frontend** | React `19.3.1`, Vite `8.4.0`, React Router `7.18.7`, Vitest `5.1.2` (local Node `v22.14.0`) | Static bundle served behind HTTPS `:443` | `Frontend/package.json`, `Frontend/vite.config.js` |
| **Backend API** | Java `21`, Spring Boot `4.2.0`, Spring Security, JWT (`jjwt 0.12.6`), PostgreSQL driver, Maven | `:8081` | `Backend/.../pom.xml`, `application.yaml` |
| **Face Recognition Service** | Python (`venv` locally `3.13.1`), FastAPI `0.165.1`, Uvicorn `0.55.0`, InsightFace `2.1` (`buffalo_l`, CPU), `psycopg2-binary 2.9.13`, `pgvector 0.5.1` | `:8000` | `FaceRecognitionService/requirements.txt`, `main.py` |
| **Database** | PostgreSQL `16` with `pgvector` extension (`0.8.7` verified in isolated scratch cluster) | `:5432` | `000_baseline_schema.sql`, `001_init_pgvector_and_student_faces.sql` |

### Confirmed face-recognition thresholds (do not change during rollout)
- `FACE_SIMILARITY_THRESHOLD=0.50`
- `FACE_DUPLICATE_THRESHOLD=0.55`

### Proposed staging / AWS topology (requires infrastructure decision)
This topology is **proposed**, not provisioned in repository code:
- **Public ingress (`:443` HTTPS only):** Reverse proxy (e.g., Nginx) or managed HTTPS load balancer serving the built frontend bundle and proxying `/api/*` and `/health` to the backend.
- **Private host / subnet:** Co-located Spring Boot (`127.0.0.1:8081`) and FastAPI (`127.0.0.1:8000`) processes. **Do not expose port `8081` or `8000` to the public internet.** Because neither `application.yaml`/`application-prod.yaml` nor `main.py` restricts binding to loopback by itself, startup commands **must** explicitly bind to `127.0.0.1` (`SERVER_ADDRESS=127.0.0.1` or `--server.address=127.0.0.1` for Spring Boot; `uvicorn main:app --host 127.0.0.1 --port 8000` for FastAPI, sizing RAM per worker since `buffalo_l` loads per process). All browser requests go through Spring Boot; browsers never call FastAPI directly.
- **Private database tier:** Managed PostgreSQL 16 (e.g., RDS) or private PostgreSQL 16 instance with `pgvector` enabled, reachable only from the application host/security group on port `5432`.

---

## 2. Database Bootstrap (Fresh Database Only)

> **Safety:** Never point these bootstrap commands at the existing local `attendance_db`. Rehearse the full sequence on a **fresh, isolated scratch database** before staging.

### Separation of roles
- **Administrator / migration-owner role (`<MIGRATION_OWNER_ROLE>`):** Runs DDL, enables `CREATE EXTENSION vector`, owns tables and sequences, and executes backup/restore operations. Never used as a runtime application credential.
- **Backend runtime role (`<BACKEND_APP_ROLE>`):** `LOGIN` (`rolcanlogin=t`), with `rolsuper`, `rolcreatedb`, `rolcreaterole`, `rolinherit`, and `rolreplication` all `false`, no DDL rights, and no access to `student_faces`.
- **Face-service runtime role (`<FACE_SVC_ROLE>`):** `LOGIN` (`rolcanlogin=t`), with `rolsuper`, `rolcreatedb`, `rolcreaterole`, `rolinherit`, and `rolreplication` all `false`, no DDL rights, **`SELECT (id)` only** on `public.students` (zero PII access), `SELECT, INSERT` on `public.student_faces`, and no access to `users`, `attendance`, `attendance_settings`, or `teacher_assignments`.

### Required SQL execution order (manual; no Flyway/Liquibase)
Production runs with `spring.jpa.hibernate.ddl-auto=validate`, so the schema **must** exist before starting Spring Boot or FastAPI.

Run with `psql -v ON_ERROR_STOP=1` as `<MIGRATION_OWNER_ROLE>` against `<STAGING_DB_NAME>` on `<STAGING_DB_HOST>`:

1. `Backend/StudentAttendenceManageSystem/src/main/resources/db/000_baseline_schema.sql`
   - Creates `users`, `students`, `attendance` (no `ON DELETE CASCADE` on `student_id`), and `attendance_settings` (fixed `id = 1`, seeded via `ON CONFLICT (id) DO NOTHING`).
2. `Backend/StudentAttendenceManageSystem/src/main/resources/db/fix_users_role_check.sql`
   - Ensures `users_role_check` allows `ADMIN`, `TEACHER`, and `STUDENT`.
3. `Backend/StudentAttendenceManageSystem/src/main/resources/db/create_teacher_assignments.sql`
   - Creates `public.teacher_assignments` with FK to `users(id) ON DELETE CASCADE`, unique constraint, and lookup index.
4. `FaceRecognitionService/sql/001_init_pgvector_and_student_faces.sql`
   - Enables `vector` extension and creates `public.student_faces` (`vector(512)`).
5. **Review and adapt** `Backend/StudentAttendenceManageSystem/src/main/resources/db/create_app_roles_template.sql`
   - Commented template only. Replace `<DATABASE_NAME>`, `<BACKEND_APP_ROLE>`, `<FACE_SVC_ROLE>`, and password placeholders using generated secrets stored in your secret manager.

Example template invocation (placeholders only — prompt interactively for password):
```bash
psql "host=<STAGING_DB_HOST> port=5432 dbname=<STAGING_DB_NAME> user=<MIGRATION_OWNER_ROLE> sslmode=verify-full sslrootcert=<PATH_TO_CA_BUNDLE>" \
  -v ON_ERROR_STOP=1 \
  -f <PATH_TO_SQL_FILE>
```

### Initial `ADMIN` account bootstrap
`000_baseline_schema.sql` intentionally does **not** seed an `ADMIN` user or hardcoded password. After schema initialization, create the first `ADMIN` account through a controlled, audited one-off process (e.g., generating a strong BCrypt hash offline and inserting one row into `public.users` with `role = 'ADMIN'`, `enabled = true`, using `<MIGRATION_OWNER_ROLE>`), storing credentials only in your secret manager. Never commit SQL containing real emails or passwords.

---

## 3. Production Environment Variable Checklist (Names Only)

Store real values in a secret manager or separate host-level restricted environment files (`chmod 600`, outside the release directories), never in Git.

> **No deployed `.env` files:** `application.yaml` auto-imports `optional:file:.env[.properties]` and `FaceRecognitionService/config.py` auto-loads `SERVICE_DIR/.env` (`override=False`). Do **not** deploy `.env` files into either service's release directory, and keep backend and face-service environment files strictly separate so `FaceRecognitionService` never inherits backend `DB_*` variables.

### Mandatory pre-start checks & validation boundary
| Check | Enforced by App Startup? | Required Operator Preflight |
|---|---|---|
| `SPRING_PROFILES_ACTIVE=prod` | **No** (omitting it activates default profile where `AutomaticAbsenceScheduler` / `AutomaticAbsenceStartup` use `matchIfMissing = true`) | Confirm `SPRING_PROFILES_ACTIVE=prod` and explicit `APP_ABSENCE_STARTUP_ENABLED=false`, `APP_ABSENCE_SCHEDULER_ENABLED=false` before start. |
| `DB_URL` `sslmode` value | **Yes** (`ProductionConfigValidator` requires `require`, `verify-ca`, or `verify-full`) | Also verify JDBC `sslrootcert` file exists, is readable by the service user, and passes a real TLS hostname handshake (not checked by `ProductionConfigValidator`). |
| `FACE_DB_SSLMODE` & `FACE_DB_SSLROOTCERT` | **Yes** (`config.py` validates `FACE_DB_SSLMODE` and checks `FACE_DB_SSLROOTCERT` file readability for `verify-ca`/`verify-full`) | Verify real `psycopg2` TLS hostname handshake against staging PostgreSQL CA bundle. |
| `DB_USERNAME`, `DB_PASSWORD`, `MAIL_USERNAME`, `MAIL_APP_PASSWORD`, `JWT_SECRET` | **Partial** (unresolved `${...}` fails Spring binding; `ProductionConfigValidator` does not check blank/weak values or JWT Base64 length) | Confirm non-blank credentials, Base64 `JWT_SECRET` (`>= 32` decoded bytes), and non-default staging database target. |
| `FACE_RECOGNITION_URL` | **No** (defaults to `http://127.0.0.1:8000`) | Verify internal loopback target (or HTTPS/private TLS if ever moved off-host). |
| `FACE_SERVICE_API_KEY` | **Partial** (each service checks `>= 32` chars independently) | Verify both services receive the exact same key value from the secret manager. |
| `FRONTEND_URL`, `CORS_ALLOWED_ORIGINS` | **Yes** (`ProductionConfigValidator` enforces non-local `https://`, no wildcards/blank entries) | Confirm values match the deployed staging frontend domain exactly. |

### Backend (`Spring Boot`, `SPRING_PROFILES_ACTIVE=prod`)
Validated at startup by `ProductionConfigValidator` and `application-prod.yaml`:
- `SPRING_PROFILES_ACTIVE=prod`
- `DB_URL` — `jdbc:postgresql://<HOST>:5432/<DB_NAME>?sslmode=verify-full&sslrootcert=<PATH_TO_CA_BUNDLE>`
  - **`verify-full` with the trusted CA bundle is strongly preferred** because it verifies server identity as well as encrypting traffic. `require` encrypts only and does **not** verify server identity.
  - `ProductionConfigValidator` rejects missing, weak (`disable`, `allow`, `prefer`), duplicate, malformed, or unknown `sslmode` values.
- `DB_USERNAME` — `<BACKEND_APP_ROLE>`
- `DB_PASSWORD` — secret manager value
- `JWT_SECRET` — Base64-encoded random secret (`>= 32` decoded bytes)
- `MAIL_USERNAME` — staging/prod SMTP account
- `MAIL_APP_PASSWORD` — secret manager value (use controlled staging recipients)
- `FRONTEND_URL` — non-local absolute `https://` URL (no `http://`, `localhost`, loopback, or wildcard)
- `CORS_ALLOWED_ORIGINS` — comma-separated non-local `https://` origins (no wildcards, paths, queries, or blank entries)
- `FACE_RECOGNITION_URL` — private internal URL (defaults to `http://127.0.0.1:8000`)
- `FACE_SERVICE_API_KEY` — shared random secret (`>= 32` chars; must match Face service)
- `FACE_SERVICE_CONNECT_TIMEOUT_MS` / `FACE_SERVICE_READ_TIMEOUT_MS` (optional; defaults `5000` / `30000`)
- `SERVER_FORWARD_HEADERS_STRATEGY` — set to `native` **only** behind a trusted reverse proxy that overwrites `X-Forwarded-For` and `X-Forwarded-Proto`
- `APP_ABSENCE_STARTUP_ENABLED=false` — **keep `false` until explicitly reviewed and approved**
- `APP_ABSENCE_SCHEDULER_ENABLED=false` — **keep `false` until explicitly reviewed and approved**
- Optional login rate-limit overrides: `AUTH_RATE_LIMIT_MAX_IP_EMAIL`, `AUTH_RATE_LIMIT_MAX_IP`, `AUTH_RATE_LIMIT_MAX_EMAIL`, `AUTH_RATE_LIMIT_WINDOW_MINUTES`, `AUTH_RATE_LIMIT_COOLDOWN_MINUTES`

### Face Recognition Service (`FastAPI`, `FACE_ENV=production`)
- `FACE_ENV=production`
- `FACE_DOCS_ENABLED=false`
- `FACE_ALLOWED_ORIGINS=` *(leave empty unless a documented browser requirement exists)*
- `FACE_DB_HOST`, `FACE_DB_PORT`, `FACE_DB_NAME`, `FACE_DB_USER` (`<FACE_SVC_ROLE>`), `FACE_DB_PASSWORD` *(set every `FACE_DB_*` explicitly; `config.py` otherwise falls back to legacy `DB_*` variables and defaults `localhost:5432/attendance_db` as `postgres`)*
- `FACE_DB_SSLMODE=verify-full` *(production rejects `disable`, `allow`, `prefer`; `verify-full` preferred over `require`)*
- `FACE_DB_SSLROOTCERT=<PATH_TO_CA_BUNDLE>` *(required and verified readable at startup for `verify-ca` / `verify-full`)*
- `FACE_SERVICE_API_KEY` — exact same `>= 32`-char secret as Backend
- `FACE_SIMILARITY_THRESHOLD=0.50`
- `FACE_DUPLICATE_THRESHOLD=0.55`
- Optional pool/upload overrides: `FACE_DB_POOL_MIN`, `FACE_DB_POOL_MAX`, `FACE_DB_CONNECT_TIMEOUT`, `FACE_DB_STATEMENT_TIMEOUT_MS`, `FACE_EMBEDDING_DIM`, `FACE_MAX_UPLOAD_BYTES`, `FACE_ALLOWED_MIME_TYPES`, `FACE_MAX_IMAGE_DIMENSION`

### Frontend (`Vite` build-time only)
- `VITE_API_BASE_URL` — **must** be explicitly set to the deployed `https://` backend origin at build time. `Frontend/vite.config.js` fails `vite build` in `production` mode if missing, blank, non-HTTPS, local/loopback, wildcard, credentialed, or malformed.
- **Never** put passwords, API keys, JWT secrets, or FastAPI URLs in `VITE_*` variables (all `VITE_*` values are compiled into public browser JS).

---

## 4. Reverse-Proxy Template

See [nginx-attendease.conf.template](nginx-attendease.conf.template) in this directory. It is a **template only** and requires adaptation and security review before use:
- Terminates TLS on `:443` and redirects `:80` to HTTPS.
- Overwrites untrusted `X-Forwarded-For` (`$remote_addr`, or trusted real-IP module if behind a load balancer) and `X-Forwarded-Proto` (`$scheme`).
- Keeps backend (`127.0.0.1:8081`) and face service (`127.0.0.1:8000`) private.
- Applies frontend-only security headers inside `location /` (preserving Spring Boot's stricter API CSP and avoiding duplicate headers on `/api/` and `/health`) with a Content Security Policy compatible with the React SPA, camera preview (`media-src 'self' blob:`, `img-src 'self' data: blob:`), and the 4 current inline `style={{...}}` attributes in `Frontend/src`.
- Note: verify the `http2` directive syntax against your target Nginx version (`listen ... ssl http2;` on older Nginx vs `http2 on;` on Nginx `>= 1.25.1`).

---

## 5. Deployment, Validation, and Rollback Checklist

### Pre-deploy & Build
- [ ] Rehearse full schema bootstrap + role template on a **fresh, isolated** PostgreSQL 16 + `pgvector` scratch database.
- [ ] Build **fresh** artifacts in clean CI/staging from reviewed commits — **never** deploy stale local `target/*.jar` or `Frontend/dist/`.
  - Backend: build with Maven (`package`) using Java 21. Default offline test runs execute H2-backed unit/integration tests only; `PostgresIntegrationTest` and `FullStackE2EWorkflowTest` are environment-gated (`PG_TEST_ENABLED=true`, etc.) and require isolated PostgreSQL 16 + `pgvector` test infrastructure.
  - Frontend: build from a clean checkout with `VITE_API_BASE_URL=https://<STAGING_API_HOST> npm run build` (hostname and optional `:port` only, no duplicate `https://`; ensures `loadEnv` cannot pick up a local `.env` file).
  - Frontend bundle scan: verify `dist/assets/*.js` contains the exact intended `https://<STAGING_API_HOST>` origin and does **not** contain `https://api.example.org`, `http://localhost`, `https://localhost`, `http://127.0.0.1`, `localhost:8081`, `127.0.0.1:8081`, `127.0.0.1:8000`, `[::1]`, or other loopback variants.
  - Face service: install pinned dependencies from `requirements.txt` in a clean virtualenv/container (do not copy local `face_storage.json` or `.env`). `requirements.txt` declares no `python_requires`: confirm Linux wheel compatibility for the target OS/arch/Python version (e.g., `onnxruntime`, `insightface`, `opencv-python`, `psycopg2-binary`) and install OS shared libraries needed by non-headless `opencv-python` (e.g., `libGL` / `libglib2.0-0`) and ONNX Runtime.
  - InsightFace model cache: `lifespan` loads `buffalo_l` on CPU at startup (default path `~/.insightface/models/buffalo_l`). Pre-warm the model directory, configure `HOME` explicitly for the non-login `systemd` service user, and ensure read permissions match that user (otherwise startup fails with `Model warm-up failed` when offline).
- [ ] Confirm no `.env` file exists inside either deployed release directory, and verify backend and face-service `EnvironmentFile=` files are separate (`chmod 600`).
- [ ] Confirm `SPRING_PROFILES_ACTIVE=prod`, `APP_ABSENCE_STARTUP_ENABLED=false`, and `APP_ABSENCE_SCHEDULER_ENABLED=false` are explicitly set (never rely on profile defaults alone).
- [ ] Confirm explicit loopback binding: `SERVER_ADDRESS=127.0.0.1` for Spring Boot and `uvicorn main:app --host 127.0.0.1 --port 8000` for FastAPI.
- [ ] Take a verified pre-deploy database backup (for upgrades).

### Start & Health Verification
1. Apply any pending reviewed SQL scripts as `<MIGRATION_OWNER_ROLE>` before starting services.
2. Start Face Recognition Service explicitly bound with `uvicorn main:app --host 127.0.0.1 --port 8000` (using its own `EnvironmentFile=`).
   - Verify readiness: `curl -sf http://127.0.0.1:8000/health` returns HTTP `200` with `"status":"UP"`, `"database":"UP"`, `"pgvector":"UP"`. (HTTP `503 DEGRADED` means DB or `pgvector` check failed; note `lifespan` allows Uvicorn to start in `DEGRADED` state if DB init fails, so always gate rollout on HTTP `200`.)
3. Start Spring Boot backend explicitly bound to `127.0.0.1:8081` (`SERVER_ADDRESS=127.0.0.1`) with `SPRING_PROFILES_ACTIVE=prod` (using its own `EnvironmentFile=`).
   - Verify liveness: `curl -sf http://127.0.0.1:8081/health` returns HTTP `200` with `{"status":"UP"}`.
   - **Important:** Spring Boot's `GET /health` is a **liveness endpoint only**. It confirms the HTTP process responds; it does **not** verify database, FastAPI, or SMTP readiness. Always verify those separately.
4. Deploy built Frontend static bundle behind HTTPS reverse proxy and confirm security headers.

### Staging Smoke Tests (Controlled Non-Production Accounts & Recipients Only)
- [ ] Open frontend over HTTPS; confirm browser camera permission (`getUserMedia`) works cleanly.
- [ ] Confirm Swagger UI / OpenAPI docs are disabled on both backend and face service.
- [ ] Confirm ports `8081`, `8000`, and `5432` are unreachable from external networks.
- [ ] Confirm `GET /api/students` without JWT returns `401 SESSION_EXPIRED`.
- [ ] Confirm login, rate limiting (`429` from client IP, not shared proxy IP), and logout.
- [ ] Confirm email delivery via ADMIN-only `POST /api/email/test?to=<STAGING_MAILBOX>` (and optionally `POST /api/email/test-absence-notification?to=<STAGING_MAILBOX>`) using **dedicated non-user staging mailboxes only**. Note that both endpoints echo the recipient address in the plain-text HTTP `200` response body.
- [ ] Test teacher creation + email OTP + teacher activation + scoped class assignment access (including unassigned teacher denial).
- [ ] Test student registration + face registration (including duplicate rejection at `0.55`) + face attendance recognition (`0.50`) + reports.
- [ ] Inspect backend and face-service logs to confirm **no** secrets, JWTs, API keys, OTPs, activation tokens, passwords, raw `DB_URL` strings, personal data, or unredacted exception stack traces (note `AutomaticAbsenceScheduler` and `AutomaticAbsenceStartup` pass full exception objects to `log.error` if enabled) appear.

### Legacy Account Note (Production Cutover)
- Existing disabled accounts carrying legacy plaintext activation tokens will require re-issuance after cutover via ADMIN-only `POST /api/auth/users/{userId}/resend-activation` (enforces a **60-second per-user-ID cooldown**; competing calls within 60 seconds return HTTP `429`).

### Rollback & Backup Restore Drill
- **Application rollback:** Retain the previous known-good JAR, frontend bundle, and face-service release artifact. If smoke tests fail, stop the new release, restore the previous artifacts, restart services, and re-verify `/health` + login.
- **Database backup:** Configure automated backups / PITR (or scheduled `pg_dump -Fc`) stored encrypted outside the DB host.
- **Restore drill:** Periodically restore a backup into a **new isolated scratch database** with `pg_restore --exit-on-error --no-owner --no-privileges`, verify row counts, constraints, and `pgvector`, then drop only the scratch database after verification. Never test restores against a live database.

---

## 6. Operational Limitations & Infrastructure Decisions Required

### Current code-level limitations
- **Single-JVM in-memory state:** `LoginRateLimiterService`, `EmailOtpService`, `AccountActivationService` resend cooldown, and `AbsenceProcessingGuard` live in memory per JVM. They reset on restart and are **not shared** across replicas. Run **one** backend instance until backed by Redis/PostgreSQL. If multiple replicas are ever deployed, keep `APP_ABSENCE_STARTUP_ENABLED=false` and `APP_ABSENCE_SCHEDULER_ENABLED=false` on secondary replicas.
- **No automated migration engine:** Flyway/Liquibase are not configured; future entity changes require accompanying manual SQL scripts and updated role grants.
- **Hardcoded JWT lifetime:** `jwt.expiration` is `86400000` ms (24 hours) in `application.yaml`.
- **Hardcoded Gmail SMTP host/port:** `application.yaml` sets `smtp.gmail.com:587`. Switching to AWS SES or another relay requires explicit Spring mail configuration changes.
- **Pre-commit SMTP in activation resend:** Email delivery occurs before DB commit to preserve rollback-on-email-failure semantics.
- **No `@Version` on `User`:** Simultaneous `activateAccount` and `resendActivationEmail` can still race at the DB row level.

### Decisions requiring AWS / infrastructure / credentials
- Hosting & containerization (EC2 systemd vs ECS/Docker), domain name, DNS, and TLS certificate issuance/renewal.
- Secret manager setup and rotation schedule (`DB_PASSWORD`, `JWT_SECRET`, `FACE_SERVICE_API_KEY`, mail credentials).
- Mail provider decision (Gmail App Password vs AWS SES) and dedicated staging test mailbox.
- RDS automated backup/PITR retention, log aggregation/rotation, uptime checks, and alerting thresholds (HTTP 5xx, `/health` 503, disk, memory for `buffalo_l` CPU inference).
- Reverse-proxy configuration and CSP review before public exposure.
