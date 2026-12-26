-- AttendEase: Fresh PostgreSQL 16 baseline schema for core Spring Boot tables.
--
-- Scope (core tables only; do NOT duplicate tables owned by other scripts):
--   - public.users
--   - public.students
--   - public.attendance
--   - public.attendance_settings (including default row id = 1 via ON CONFLICT DO NOTHING)
--
-- IMPORTANT:
--   Neither Flyway nor Liquibase is configured in this Spring Boot project.
--   Production runs with spring.jpa.hibernate.ddl-auto=validate, so a fresh
--   database MUST be initialized manually BEFORE starting Spring Boot or FastAPI.
--
-- Required execution order on a completely empty PostgreSQL 16 database
-- (run as a database administrator/owner account):
--   1. Backend/StudentAttendenceManageSystem/src/main/resources/db/000_baseline_schema.sql
--   2. Backend/StudentAttendenceManageSystem/src/main/resources/db/fix_users_role_check.sql
--   3. Backend/StudentAttendenceManageSystem/src/main/resources/db/create_teacher_assignments.sql
--   4. FaceRecognitionService/sql/001_init_pgvector_and_student_faces.sql
--
-- After schema initialization, review and adapt (do NOT run unedited):
--   Backend/StudentAttendenceManageSystem/src/main/resources/db/create_app_roles_template.sql
--
-- Safety / idempotency:
--   - Safe for a fresh empty database and safe to rerun (IF NOT EXISTS / ON CONFLICT DO NOTHING).
--   - Does NOT drop, alter, truncate, or overwrite existing tables or rows.
--   - Column types, nullability, lengths, unique constraints, foreign keys, and
--     check constraints match the JPA entities in com.example.attendance.entity.

BEGIN;

-- ---------------------------------------------------------------------------
-- 1. public.users (matches User.java)
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.users (
    id                      BIGSERIAL PRIMARY KEY,
    name                    VARCHAR(255) NOT NULL,
    email                   VARCHAR(255) NOT NULL,
    password                VARCHAR(255) NOT NULL,
    role                    VARCHAR(255) NOT NULL,
    enabled                 BOOLEAN NOT NULL DEFAULT TRUE,
    activation_token        VARCHAR(255),
    activation_token_expiry TIMESTAMPTZ,
    CONSTRAINT uk_users_email UNIQUE (email),
    CONSTRAINT uk_users_activation_token UNIQUE (activation_token),
    CONSTRAINT users_role_check CHECK (
        ((role)::text = ANY ((ARRAY[
            'ADMIN'::character varying,
            'TEACHER'::character varying,
            'STUDENT'::character varying
        ])::text[]))
    )
);

-- ---------------------------------------------------------------------------
-- 2. public.students (matches Student.java)
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.students (
    id             BIGSERIAL PRIMARY KEY,
    roll_number    VARCHAR(255) NOT NULL,
    full_name      VARCHAR(255) NOT NULL,
    email          VARCHAR(255),
    department     VARCHAR(255),
    year           VARCHAR(255),
    section        VARCHAR(255),
    active         BOOLEAN NOT NULL DEFAULT TRUE,
    email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT uk_students_roll_number UNIQUE (roll_number),
    CONSTRAINT uk_students_email UNIQUE (email)
);

-- ---------------------------------------------------------------------------
-- 3. public.attendance (matches Attendance.java)
--    Note: attendance.student_id intentionally has NO ON DELETE CASCADE
--    to match the JPA mapping (@ManyToOne without DB-level cascade).
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.attendance (
    id              BIGSERIAL PRIMARY KEY,
    student_id      BIGINT NOT NULL
                    REFERENCES public.students(id),
    attendance_date DATE NOT NULL,
    status          VARCHAR(255) NOT NULL,
    marked_at       TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT uk_attendance_student_date UNIQUE (student_id, attendance_date),
    CONSTRAINT attendance_status_check CHECK (
        ((status)::text = ANY ((ARRAY[
            'PRESENT'::character varying,
            'ABSENT'::character varying,
            'LATE'::character varying
        ])::text[]))
    )
);

-- ---------------------------------------------------------------------------
-- 4. public.attendance_settings (matches AttendanceSettings.java)
--    Fixed application ID = 1 (no sequence / no BIGSERIAL).
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.attendance_settings (
    id                    BIGINT PRIMARY KEY,
    closing_time          TIME WITHOUT TIME ZONE NOT NULL,
    working_days          VARCHAR(100) NOT NULL,
    notifications_enabled BOOLEAN NOT NULL DEFAULT TRUE
);

INSERT INTO public.attendance_settings (
    id,
    closing_time,
    working_days,
    notifications_enabled
)
VALUES (
    1,
    TIME '17:15:00',
    'MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY,SATURDAY',
    TRUE
)
ON CONFLICT (id) DO NOTHING;

COMMIT;
