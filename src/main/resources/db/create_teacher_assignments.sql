-- AttendEase: Create public.teacher_assignments for backend-enforced teacher class scoping.
--
-- IMPORTANT:
--   Neither Flyway nor Liquibase is configured in this Spring Boot project.
--   Spring Boot does NOT run this script automatically; apply it manually
--   with psql or pgAdmin when initializing or upgrading a database.
--
-- SAFETY:
--   - Safe to rerun (IF NOT EXISTS).
--   - Does NOT modify or delete any existing rows in users, students, attendance, or student_faces.
--   - Does NOT invent assignments for existing teachers (fail-closed by design:
--     unassigned teachers receive no class data until an ADMIN assigns classes).

BEGIN;

CREATE TABLE IF NOT EXISTS public.teacher_assignments (
    id          BIGSERIAL PRIMARY KEY,
    teacher_id  BIGINT NOT NULL
                REFERENCES public.users(id) ON DELETE CASCADE,
    department  VARCHAR(100) NOT NULL,
    year        VARCHAR(50) NOT NULL,
    section     VARCHAR(20) NOT NULL,
    CONSTRAINT uk_teacher_assignment UNIQUE (teacher_id, department, year, section)
);

CREATE INDEX IF NOT EXISTS idx_teacher_assignments_teacher_id
    ON public.teacher_assignments (teacher_id);

COMMIT;
