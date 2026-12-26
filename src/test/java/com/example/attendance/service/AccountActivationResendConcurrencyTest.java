package com.example.attendance.service;

import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.exception.TooManyRequestsException;
import com.example.attendance.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AccountActivationResendConcurrencyTest {

    private static final Instant START_TIME = Instant.parse("2026-12-26T12:00:00Z");

    @Test
    void concurrentResendsAllowOnlyOneWinnerOneDbWriteAndOneEmail() throws Exception {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(42L)).thenAnswer(inv -> Optional.of(pendingTeacher(42L, "t@test.local")));
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger rateLimited = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        service.resendActivationEmail(42L);
                        successes.incrementAndGet();
                    } catch (TooManyRequestsException ex) {
                        rateLimited.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(ex);
                    }
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS), "Worker threads did not become ready");
            start.countDown();

            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertEquals(1, successes.get());
        assertEquals(threads - 1, rateLimited.get());
        verify(userRepo, times(1)).saveAndFlush(any(User.class));
        verify(emailService, times(1)).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void cooldownBlocksBeforeSixtySecondsAndAllowsAtExactlySixtySeconds() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(7L)).thenAnswer(inv -> Optional.of(pendingTeacher(7L, "t7@test.local")));
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        service.resendActivationEmail(7L);
        verify(emailService, times(1)).sendEmail(anyString(), anyString(), anyString());

        clock.advance(Duration.ofSeconds(59));
        assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(7L));
        verify(emailService, times(1)).sendEmail(anyString(), anyString(), anyString());

        clock.advance(Duration.ofSeconds(1));
        service.resendActivationEmail(7L);
        verify(emailService, times(2)).sendEmail(anyString(), anyString(), anyString());
        verify(userRepo, times(2)).saveAndFlush(any(User.class));
    }

    @Test
    void databaseWriteFailureReleasesReservationAndDoesNotSendEmail() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(9L)).thenAnswer(inv -> Optional.of(pendingTeacher(9L, "t9@test.local")));
        when(userRepo.saveAndFlush(any(User.class)))
                .thenThrow(new DataAccessResourceFailureException("db down"))
                .thenAnswer(inv -> inv.getArgument(0));

        assertThrows(DataAccessResourceFailureException.class, () -> service.resendActivationEmail(9L));
        verifyNoInteractions(emailService);

        // Reservation was released, so immediate retry succeeds at the exact same instant.
        service.resendActivationEmail(9L);
        verify(userRepo, times(2)).saveAndFlush(any(User.class));
        verify(emailService, times(1)).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void emailFailureReleasesReservationForImmediateRetry() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(11L)).thenAnswer(inv -> Optional.of(pendingTeacher(11L, "t11@test.local")));
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new RuntimeException("smtp down"))
                .doNothing()
                .when(emailService).sendEmail(anyString(), anyString(), anyString());

        assertThrows(RuntimeException.class, () -> service.resendActivationEmail(11L));

        service.resendActivationEmail(11L);
        verify(emailService, times(2)).sendEmail(anyString(), anyString(), anyString());
        verify(userRepo, times(2)).saveAndFlush(any(User.class));
    }

    @Test
    void lateFailureFromOlderRequestDoesNotEraseNewerReservation() throws Exception {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(15L)).thenAnswer(inv -> Optional.of(pendingTeacher(15L, "t15@test.local")));
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        CountDownLatch firstInsideEmail = new CountDownLatch(1);
        CountDownLatch allowFirstToFail = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger();

        doAnswer(inv -> {
            if (callCount.incrementAndGet() == 1) {
                firstInsideEmail.countDown();
                assertTrue(allowFirstToFail.await(5, TimeUnit.SECONDS), "Timed out waiting to fail first request");
                throw new RuntimeException("late smtp failure");
            }
            return null;
        }).when(emailService).sendEmail(anyString(), anyString(), anyString());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> firstFuture = executor.submit(() -> service.resendActivationEmail(15L));
            assertTrue(firstInsideEmail.await(5, TimeUnit.SECONDS), "First request did not reach sendEmail");

            // Advance past cooldown and let a newer request reserve and succeed.
            clock.advance(Duration.ofSeconds(61));
            service.resendActivationEmail(15L);

            // Release the older request to fail; it must not clear the newer reservation.
            allowFirstToFail.countDown();
            assertThrows(Exception.class, () -> firstFuture.get(5, TimeUnit.SECONDS));

            clock.advance(Duration.ofSeconds(10));
            assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(15L));
            verify(emailService, times(2)).sendEmail(anyString(), anyString(), anyString());
        } finally {
            allowFirstToFail.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void transactionRollbackReleasesReservationOnceEvenAfterException() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(21L)).thenAnswer(inv -> Optional.of(pendingTeacher(21L, "t21@test.local")));
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        // Scenario 1: commit-time rollback after sendEmail returned normally.
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.resendActivationEmail(21L);
            List<TransactionSynchronization> syncs =
                    new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(1, syncs.size());

            syncs.get(0).afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        // Retry succeeds immediately after rollback.
        service.resendActivationEmail(21L);

        // Scenario 2: email failure already released via catch; subsequent afterCompletion at same Instant
        // must be a no-op so a newer reservation placed at the exact same Instant stays intact.
        clock.advance(Duration.ofSeconds(60));
        doThrow(new RuntimeException("smtp failed"))
                .doNothing()
                .when(emailService).sendEmail(anyString(), anyString(), anyString());

        List<TransactionSynchronization> failedAttemptSyncs;
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThrows(RuntimeException.class, () -> service.resendActivationEmail(21L));
            failedAttemptSyncs = new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(1, failedAttemptSyncs.size());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        // Immediate retry at the exact same Instant acquires the cooldown.
        service.resendActivationEmail(21L);

        // Now fire the failed attempt's rollback callback; idempotency guard prevents double release.
        failedAttemptSyncs.get(0).afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(21L));
    }

    @Test
    void commitAndUnknownCompletionStatusRetainReservation() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(31L)).thenAnswer(inv -> Optional.of(pendingTeacher(31L, "t31@test.local")));
        when(userRepo.findById(32L)).thenAnswer(inv -> Optional.of(pendingTeacher(32L, "t32@test.local")));
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.resendActivationEmail(31L);
            List<TransactionSynchronization> syncs =
                    new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(1, syncs.size());
            syncs.get(0).afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(31L));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.resendActivationEmail(32L);
            List<TransactionSynchronization> syncs =
                    new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(1, syncs.size());
            syncs.get(0).afterCompletion(TransactionSynchronization.STATUS_UNKNOWN);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(32L));
    }

    @Test
    void pruningRemovesExpiredEntriesAboveThresholdWithoutRemovingActiveReservations() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        ThreadSafeMutableClock clock = new ThreadSafeMutableClock(START_TIME);

        AccountActivationService service = new AccountActivationService(
                userRepo, encoder, emailService, "http://localhost:5173", clock);

        when(userRepo.findById(anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            return Optional.of(pendingTeacher(id, "u" + id + "@test.local"));
        });
        when(userRepo.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        for (long id = 1; id <= AccountActivationService.PRUNE_THRESHOLD; id++) {
            service.resendActivationEmail(id);
        }
        assertEquals(AccountActivationService.PRUNE_THRESHOLD, service.getLastResendCacheSize());

        // Advance so those entries are expired, then add one active entry to exceed threshold.
        clock.advance(Duration.ofSeconds(60));
        long activeId = AccountActivationService.PRUNE_THRESHOLD + 1L;
        service.resendActivationEmail(activeId);
        // Before triggering prune (size became 1001 after insertion), next call prunes expired entries.
        assertEquals(AccountActivationService.PRUNE_THRESHOLD + 1, service.getLastResendCacheSize());

        clock.advance(Duration.ofSeconds(1));
        long triggerId = AccountActivationService.PRUNE_THRESHOLD + 2L;
        service.resendActivationEmail(triggerId);

        assertEquals(2, service.getLastResendCacheSize());
        // Both recent entries remain protected by cooldown.
        assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(activeId));
        assertThrows(TooManyRequestsException.class, () -> service.resendActivationEmail(triggerId));
    }

    private User pendingTeacher(Long id, String email) {
        User user = new User();
        user.setId(id);
        user.setName("Pending Teacher");
        user.setEmail(email);
        user.setPassword("encoded-placeholder");
        user.setRole(Role.TEACHER);
        user.setEnabled(false);
        user.setActivationToken("legacy-token-" + id);
        user.setActivationTokenExpiry(START_TIME.plusSeconds(3600));
        return user;
    }

    static class ThreadSafeMutableClock extends Clock {
        private final AtomicReference<Instant> current;

        ThreadSafeMutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration duration) {
            current.updateAndGet(now -> now.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
