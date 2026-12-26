package com.example.attendance;

import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.User;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "PG_TEST_ENABLED", matches = "true")
class PostgresIntegrationTest {

    static final String EXPECTED_TEST_HOST = "127.0.0.1";
    static final int EXPECTED_TEST_PORT = 55432;
    static final String EXPECTED_TEST_DB = "attendease_pgvector_test";

    static int validateTestTarget(String host, String rawPort, String db) {
        if (!EXPECTED_TEST_HOST.equals(host)) {
            throw new IllegalStateException("Refusing test connection: host must be exactly 127.0.0.1");
        }
        if (rawPort == null || rawPort.isEmpty()) {
            throw new IllegalStateException("Refusing test connection: port must be a valid integer");
        }
        int port;
        try {
            port = Integer.parseInt(rawPort);
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("Refusing test connection: port must be a valid integer");
        }
        if (!String.valueOf(EXPECTED_TEST_PORT).equals(rawPort) || port == 5432 || port != EXPECTED_TEST_PORT) {
            throw new IllegalStateException("Refusing test connection: port must be exactly 55432");
        }
        if (!EXPECTED_TEST_DB.equals(db)) {
            throw new IllegalStateException("Refusing test connection: database must be exactly attendease_pgvector_test");
        }
        return port;
    }

    @DynamicPropertySource
    static void registerPostgresProperties(DynamicPropertyRegistry registry) {
        String host = System.getenv().getOrDefault("PG_TEST_HOST", EXPECTED_TEST_HOST);
        String port = System.getenv().getOrDefault("PG_TEST_PORT", String.valueOf(EXPECTED_TEST_PORT));
        String db = System.getenv().getOrDefault("PG_TEST_DB", EXPECTED_TEST_DB);
        String user = System.getenv().getOrDefault("PG_TEST_USER", "attendease_test");
        String password = System.getenv().getOrDefault("PG_TEST_PASSWORD", "");

        int validatedPort = validateTestTarget(host, port, db);

        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + EXPECTED_TEST_HOST + ":" + validatedPort + "/" + EXPECTED_TEST_DB);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private AttendanceRepository attendanceRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    @BeforeAll
    void verifyIsolatedPostgresTarget() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        Integer port = jdbcTemplate.queryForObject("SELECT inet_server_port()", Integer.class);
        assertEquals(EXPECTED_TEST_DB, dbName, "Must connect only to isolated test database");
        assertNotEquals("attendance_db", dbName, "Must never connect to attendance_db");
        assertNotNull(port);
        assertEquals(EXPECTED_TEST_PORT, port, "Must connect only to isolated PostgreSQL port 55432");
        assertNotEquals(5432, port, "Must never connect to live PostgreSQL port 5432");
    }

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.execute("TRUNCATE TABLE attendance, students, users RESTART IDENTITY CASCADE");
    }

    @Test
    void schemaAndRoleCheckConstraintScriptAreIdempotentAndEnforceValidRoles() {
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                new ClassPathResource("db/fix_users_role_check.sql"),
                new ClassPathResource("db/create_teacher_assignments.sql")
        );
        // Apply twice to confirm both scripts are idempotent on real PostgreSQL.
        populator.execute(dataSource);
        populator.execute(dataSource);

        // Verify valid roles persist cleanly.
        for (Role role : Role.values()) {
            User u = new User();
            u.setName(role.name() + " User");
            u.setEmail(role.name().toLowerCase() + "@pgtest.local");
            u.setPassword("hashed-test-pw");
            u.setRole(role);
            u.setEnabled(true);
            assertNotNull(userRepository.saveAndFlush(u).getId());
        }

        // Verify invalid role is rejected by users_role_check with SQLState 23514.
        DataIntegrityViolationException ex = assertThrows(
                DataIntegrityViolationException.class,
                () -> jdbcTemplate.update(
                        "INSERT INTO users (name, email, password, role, enabled) VALUES (?, ?, ?, ?, true)",
                        "Bad Role", "bad@pgtest.local", "pw", "SUPERADMIN"
                )
        );
        assertEquals("23514", extractSqlState(ex), "Expected PostgreSQL check_violation (23514)");

        // Verify unique email violation yields PostgreSQL SQLState 23505.
        DataIntegrityViolationException dupEmail = assertThrows(
                DataIntegrityViolationException.class,
                () -> jdbcTemplate.update(
                        "INSERT INTO users (name, email, password, role, enabled) VALUES (?, ?, ?, ?, true)",
                        "Dup", "admin@pgtest.local", "pw", "ADMIN"
                )
        );
        assertEquals("23505", extractSqlState(dupEmail), "Expected PostgreSQL unique_violation (23505)");

        // Verify PostgreSQL column default boolean true on users.enabled exists.
        Boolean defaultEnabled = jdbcTemplate.queryForObject(
                "WITH inserted AS (INSERT INTO users (name, email, password, role) VALUES ('Def', 'def@pgtest.local', 'pw', 'TEACHER') RETURNING enabled) SELECT enabled FROM inserted",
                Boolean.class
        );
        assertEquals(Boolean.TRUE, defaultEnabled);
    }

    @Test
    void concurrentDuplicateAttendanceAllowsExactlyOneInsert() throws Exception {
        Student student = saveStudent("PG-001", "Alice", "alice@pgtest.local", true);
        LocalDate date = LocalDate.of(2026, 12, 26);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        try {
            Runnable attempt = () -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    transactionTemplate.executeWithoutResult(status -> {
                        Attendance a = new Attendance();
                        a.setStudent(student);
                        a.setDate(date);
                        a.setStatus(AttendanceStatus.PRESENT);
                        attendanceRepository.saveAndFlush(a);
                    });
                    successes.incrementAndGet();
                } catch (DataIntegrityViolationException ex) {
                    assertEquals("23505", extractSqlState(ex));
                    conflicts.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail("Interrupted during concurrency test");
                }
            };

            Future<?> f1 = pool.submit(attempt);
            Future<?> f2 = pool.submit(attempt);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, successes.get(), "Exactly one concurrent insert must succeed");
        assertEquals(1, conflicts.get(), "Exactly one concurrent insert must hit unique_violation");
        assertEquals(1, attendanceRepository.count());
    }

    @Test
    void transactionRollsBackAttendanceInsertOnFailure() {
        Student student = saveStudent("PG-002", "Bob", "bob@pgtest.local", true);
        LocalDate date = LocalDate.of(2026, 12, 25);

        assertThrows(IllegalStateException.class, () ->
                transactionTemplate.executeWithoutResult(status -> {
                    Attendance a = new Attendance();
                    a.setStudent(student);
                    a.setDate(date);
                    a.setStatus(AttendanceStatus.PRESENT);
                    attendanceRepository.saveAndFlush(a);
                    throw new IllegalStateException("Simulated downstream failure");
                })
        );

        assertEquals(0, attendanceRepository.count(), "Rolled-back transaction must leave zero rows");
    }

    @Test
    void studentAndAttendanceRepositoriesWorkWithPaginationAndCaseInsensitiveLookup() {
        Student s1 = saveStudent("PG-101", "Charlie", "Charlie@PgTest.Local", true);
        Student s2 = saveStudent("PG-102", "Dana", "dana@pgtest.local", true);
        saveStudent("PG-103", "Eli", "eli@pgtest.local", false);

        assertTrue(studentRepository.findByEmailIgnoreCase("charlie@pgtest.local").isPresent());
        assertTrue(studentRepository.findByRollNumber("PG-102").isPresent());
        assertTrue(studentRepository.existsByRollNumber("PG-103"));
        assertEquals(2L, studentRepository.countByActiveTrue());

        Page<Student> page = studentRepository.findAll(PageRequest.of(0, 2, Sort.by("rollNumber").ascending()));
        assertEquals(3L, page.getTotalElements());
        assertEquals(2, page.getContent().size());
        assertEquals("PG-101", page.getContent().get(0).getRollNumber());
        assertEquals("PG-102", page.getContent().get(1).getRollNumber());

        LocalDate d1 = LocalDate.of(2026, 12, 20);
        LocalDate d2 = LocalDate.of(2026, 12, 21);
        Attendance a1 = saveAttendance(s1, d1, AttendanceStatus.PRESENT);
        saveAttendance(s1, d2, AttendanceStatus.ABSENT);
        saveAttendance(s2, d1, AttendanceStatus.PRESENT);

        assertTrue(attendanceRepository.existsByStudent_IdAndDate(s1.getId(), d1));
        assertFalse(attendanceRepository.existsByStudent_IdAndDateAndIdNot(s1.getId(), d1, a1.getId()));
        assertEquals(2L, attendanceRepository.countByDateAndStatus(d1, AttendanceStatus.PRESENT));
        assertEquals(1L, attendanceRepository.countByDateAndStatus(d2, AttendanceStatus.ABSENT));

        List<Attendance> byStudent = attendanceRepository.findByStudent_IdOrderByDateDesc(s1.getId());
        assertEquals(2, byStudent.size());
        assertEquals(d2, byStudent.get(0).getDate());

        List<Attendance> byDate = attendanceRepository.findByDateOrderByStudent_IdAsc(d1);
        assertEquals(2, byDate.size());
        assertEquals(s1.getId(), byDate.get(0).getStudent().getId());
        assertEquals(s2.getId(), byDate.get(1).getStudent().getId());
    }

    @Test
    void duplicateStudentRollNumberAndEmailRaiseUniqueViolation() {
        saveStudent("PG-DUP", "First", "first@pgtest.local", true);

        DataIntegrityViolationException dupRoll = assertThrows(
                DataIntegrityViolationException.class,
                () -> saveStudent("PG-DUP", "Second", "second@pgtest.local", true)
        );
        assertEquals("23505", extractSqlState(dupRoll));

        DataIntegrityViolationException dupEmail = assertThrows(
                DataIntegrityViolationException.class,
                () -> saveStudent("PG-OTHER", "Third", "first@pgtest.local", true)
        );
        assertEquals("23505", extractSqlState(dupEmail));
    }

    private Student saveStudent(String roll, String name, String email, boolean active) {
        Student s = new Student();
        s.setRollNumber(roll);
        s.setFullName(name);
        s.setEmail(email);
        s.setDepartment("CS");
        s.setYear("3");
        s.setSection("A");
        s.setActive(active);
        s.setEmailVerified(true);
        return studentRepository.saveAndFlush(s);
    }

    private Attendance saveAttendance(Student student, LocalDate date, AttendanceStatus status) {
        Attendance a = new Attendance();
        a.setStudent(student);
        a.setDate(date);
        a.setStatus(status);
        return attendanceRepository.saveAndFlush(a);
    }

    private String extractSqlState(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof SQLException sqlEx && sqlEx.getSQLState() != null) {
                return sqlEx.getSQLState();
            }
            cur = cur.getCause();
        }
        return null;
    }
}
