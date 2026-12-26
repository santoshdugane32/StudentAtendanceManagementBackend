package com.example.attendance;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PostgresTestTargetGuardTest {

    @Test
    void acceptsExactIsolatedTestTargetOnly() {
        int port = PostgresIntegrationTest.validateTestTarget(
                "127.0.0.1",
                "55432",
                "attendease_pgvector_test"
        );
        assertEquals(55432, port);
    }

    @Test
    void rejectsNullBlankAndWhitespacePaddedInputsWithoutEchoingValues() {
        String[][] invalidTargets = {
                {null, "55432", "attendease_pgvector_test"},
                {"", "55432", "attendease_pgvector_test"},
                {"   ", "55432", "attendease_pgvector_test"},
                {" 127.0.0.1", "55432", "attendease_pgvector_test"},
                {"127.0.0.1 ", "55432", "attendease_pgvector_test"},
                {"127.0.0.1", null, "attendease_pgvector_test"},
                {"127.0.0.1", "", "attendease_pgvector_test"},
                {"127.0.0.1", "   ", "attendease_pgvector_test"},
                {"127.0.0.1", " 55432", "attendease_pgvector_test"},
                {"127.0.0.1", "55432 ", "attendease_pgvector_test"},
                {"127.0.0.1", "55432", null},
                {"127.0.0.1", "55432", ""},
                {"127.0.0.1", "55432", "   "},
                {"127.0.0.1", "55432", " attendease_pgvector_test"},
                {"127.0.0.1", "55432", "attendease_pgvector_test "}
        };

        for (String[] target : invalidTargets) {
            assertThrows(
                    IllegalStateException.class,
                    () -> PostgresIntegrationTest.validateTestTarget(target[0], target[1], target[2])
            );
        }
    }

    @Test
    void rejectsNonLoopbackHostsInvalidPortsAndNonTestDatabasesWithoutEchoingSecrets() {
        String sentinel = "sentinel-never-echo";
        String[][] invalidTargets = {
                // Non-127.0.0.1 hosts
                {"localhost", "55432", "attendease_pgvector_test"},
                {"::1", "55432", "attendease_pgvector_test"},
                {"[::1]", "55432", "attendease_pgvector_test"},
                {"10.0.0.5", "55432", "attendease_pgvector_test"},
                {"db." + sentinel + ".local", "55432", "attendease_pgvector_test"},
                // Invalid ports
                {"127.0.0.1", "5432", "attendease_pgvector_test"},
                {"127.0.0.1", "55433", "attendease_pgvector_test"},
                {"127.0.0.1", "+55432", "attendease_pgvector_test"},
                {"127.0.0.1", "055432", "attendease_pgvector_test"},
                {"127.0.0.1", "port-" + sentinel, "attendease_pgvector_test"},
                // Non-test or manipulated database names
                {"127.0.0.1", "55432", "attendance_db"},
                {"127.0.0.1", "55432", "ATTENDANCE_DB"},
                {"127.0.0.1", "55432", "other_db_" + sentinel},
                {"127.0.0.1", "55432", "ATTENDEASE_PGVECTOR_TEST"},
                {"127.0.0.1", "55432", "attendease_pgvector_test?options=" + sentinel}
        };

        for (String[] target : invalidTargets) {
            IllegalStateException ex = assertThrows(
                    IllegalStateException.class,
                    () -> PostgresIntegrationTest.validateTestTarget(target[0], target[1], target[2])
            );
            assertFalse(ex.getMessage().contains(sentinel));
            assertFalse(ex.getMessage().contains("jdbc:"));
        }
    }
}
