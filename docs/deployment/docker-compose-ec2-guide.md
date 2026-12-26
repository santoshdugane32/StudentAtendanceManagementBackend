# AttendEase — Isolated EC2 Docker Deployment & Rollback Guide

> **Safety:** Keep this stack completely isolated from any other application on the host (e.g., LUXORA). Never share containers, networks, volumes, databases, or `.env` files. Keep `APP_ABSENCE_STARTUP_ENABLED=false`, `APP_ABSENCE_SCHEDULER_ENABLED=false`, `FACE_SIMILARITY_THRESHOLD=0.50`, and `FACE_DUPLICATE_THRESHOLD=0.55`.

---

## 1. Host Prerequisites & Capacity Check

Verify capacity before deploying (especially if sharing an EC2 instance):

```bash
free -h && df -h / && uname -m && docker stats --no-stream
```

- Minimum safe budget for AttendEase alone: **4 GB RAM** (tight; add 2 GB swap, keep `-Xmx768m` and `--workers 1`) or **8 GB RAM** (comfortable).
- If co-hosting with LUXORA, ensure **≥3 GB free RAM headroom** and **≥10 GB free disk** so neither stack triggers OOM kills.

---

## 2. Generate Internal PostgreSQL CA + TLS Certificate (Outside Git)

Required because `SPRING_PROFILES_ACTIVE=prod` enforces `sslmode=verify-full` and `FaceRecognitionService` enforces `FACE_DB_SSLMODE=verify-full`:

```bash
sudo mkdir -p /etc/attendease/tls
sudo openssl genrsa -out /etc/attendease/tls/ca.key 4096
sudo openssl req -x509 -new -nodes -key /etc/attendease/tls/ca.key -sha256 -days 3650 \
  -subj "/CN=attendease-internal-ca" -out /etc/attendease/tls/ca.crt

sudo openssl genrsa -out /etc/attendease/tls/server.key 2048
sudo openssl req -new -key /etc/attendease/tls/server.key -subj "/CN=attendease-postgres" \
  -out /tmp/pg-server.csr
echo "subjectAltName=DNS:attendease-postgres" | sudo tee /tmp/pg-ext.cnf > /dev/null
sudo openssl x509 -req -in /tmp/pg-server.csr -CA /etc/attendease/tls/ca.crt \
  -CAkey /etc/attendease/tls/ca.key -CAcreateserial -out /etc/attendease/tls/server.crt \
  -days 825 -sha256 -extfile /tmp/pg-ext.cnf
sudo rm -f /tmp/pg-server.csr /tmp/pg-ext.cnf

# PostgreSQL requires server.key owned by uid 999 (postgres) with mode 600
sudo chown 999:999 /etc/attendease/tls/server.key
sudo chmod 600 /etc/attendease/tls/server.key /etc/attendease/tls/ca.key
sudo chmod 644 /etc/attendease/tls/ca.crt /etc/attendease/tls/server.crt
```

*(If using AWS RDS PostgreSQL instead of containerized `attendease-postgres`, replace `ca.crt` with the AWS RDS global bundle and point `DB_URL` / `FACE_DB_*` to the RDS endpoint.)*

---

## 3. Create Restricted Host Environment Files (`chmod 600`, Outside Git)

1. **`/etc/attendease/pg.env`:** `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` (migration owner role).
2. **`/etc/attendease/backend.env`:** `DB_URL=jdbc:postgresql://attendease-postgres:5432/<DB>?sslmode=verify-full&sslrootcert=/etc/attendease/ca.crt`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET` (Base64, `>= 32` decoded bytes), `MAIL_USERNAME`, `MAIL_APP_PASSWORD`, `FRONTEND_URL=https://<VERCEL_OR_CUSTOM_DOMAIN>`, `CORS_ALLOWED_ORIGINS=https://<VERCEL_OR_CUSTOM_DOMAIN>`, `FACE_SERVICE_API_KEY` (`>= 32` chars).
3. **`/etc/attendease/face.env`:** `FACE_DB_NAME`, `FACE_DB_USER`, `FACE_DB_PASSWORD`, `FACE_SERVICE_API_KEY` (exact same value as Backend).

```bash
sudo chmod 600 /etc/attendease/pg.env /etc/attendease/backend.env /etc/attendease/face.env
```

---

## 4. Start Database & Bootstrap Schema (Fresh DB Only)

```bash
docker compose -f docker-compose.prod.yml up -d attendease-postgres
```

Wait until healthy, then apply the 5 SQL scripts in order inside `attendease-postgres` (`psql -v ON_ERROR_STOP=1`):
1. `000_baseline_schema.sql`
2. `fix_users_role_check.sql`
3. `create_teacher_assignments.sql`
4. `FaceRecognitionService/sql/001_init_pgvector_and_student_faces.sql`
5. Adapted copy of `create_app_roles_template.sql` (stored outside Git, real passwords)
6. One-off audited initial `ADMIN` row (offline BCrypt hash; never committed)

---

## 5. Build & Start Face Service + Backend

```bash
docker compose -f docker-compose.prod.yml up -d --build attendease-face attendease-backend
docker compose -f docker-compose.prod.yml ps
```

Verify health:
```bash
docker exec attendease-face curl -sf http://127.0.0.1:8000/health
curl -sf http://127.0.0.1:8081/health
```

---

## 6. Enable Public HTTPS (Caddy Reverse Proxy)

Install Caddy on the EC2 host (ports `80` and `443` open; `5432`, `8000`, and `8081` remain closed publicly), adapt `docs/deployment/Caddyfile.template` with your real approved API domain pointing to the EC2 IP, and reload Caddy.

Then set Vercel production environment variable **`VITE_API_BASE_URL`** to `https://<API_DOMAIN>` and redeploy the Frontend.

---

## 7. Rollback & Backup

- **Backup:** Schedule encrypted off-host `pg_dump -Fc` backups:
  `docker exec attendease-postgres pg_dump -U <OWNER> -Fc <DB> > backup.dump`
- **Restore drill:** Restore into a **separate** scratch DB with `pg_restore --exit-on-error --no-owner --no-privileges`.
- **Rollback:** Retag/pull previous known-good image tags (`BACKEND_IMAGE`, `FACE_IMAGE`), run `docker compose -f docker-compose.prod.yml up -d`, and re-verify both `/health` endpoints + login.
