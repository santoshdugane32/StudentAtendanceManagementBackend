-- AttendEase: Ensure public.users.users_role_check allows ADMIN, TEACHER, and STUDENT.
--
-- IMPORTANT:
--   Neither Flyway nor Liquibase is configured in this Spring Boot project.
--   Spring Boot does NOT run this script automatically; apply it manually
--   with psql or pgAdmin when initializing or upgrading an existing database.
--
-- Safe to rerun: drops the constraint only if present and recreates it inside
-- a single transaction without modifying or deleting any existing rows.

BEGIN;

ALTER TABLE public.users
    DROP CONSTRAINT IF EXISTS users_role_check;

ALTER TABLE public.users
    ADD CONSTRAINT users_role_check
    CHECK (((role)::text = ANY ((ARRAY[
        'ADMIN'::character varying,
        'TEACHER'::character varying,
        'STUDENT'::character varying
    ])::text[])));

COMMIT;
