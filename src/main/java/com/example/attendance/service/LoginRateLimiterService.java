package com.example.attendance.service;

import com.example.attendance.exception.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Single-instance, in-memory login brute-force protection.
 *
 * Uses three independent sliding-window trackers with temporary cooldowns:
 *   1. Per (IP + normalized email): stops rapid guessing against one account
 *      from one client without locking out legitimate users on other IPs.
 *   2. Per IP: stops password-spraying across many accounts from one IP.
 *   3. Per normalized email (high ceiling): slows distributed botnet guessing
 *      without permanent account lockout.
 *
 * Limitation: State is held in memory per JVM instance. It resets on restart
 * and is not shared across horizontally scaled instances. For multi-instance
 * deployments, replace with Redis or a shared database-backed store.
 */
@Service
public class LoginRateLimiterService {

    static final String RATE_LIMITED_MESSAGE =
            "Too many login attempts. Please try again later.";
    private static final int MAX_TRACKED_KEYS = 10_000;

    private final int maxFailuresPerIpEmail;
    private final int maxFailuresPerIp;
    private final int maxFailuresPerEmail;
    private final Duration window;
    private final Duration cooldown;
    private final Clock clock;

    private final ConcurrentMap<String, Bucket> ipEmailBuckets = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Bucket> ipBuckets = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Bucket> emailBuckets = new ConcurrentHashMap<>();

    @Autowired
    public LoginRateLimiterService(
            @Value("${app.auth.rate-limit.max-failures-per-ip-email:5}") int maxFailuresPerIpEmail,
            @Value("${app.auth.rate-limit.max-failures-per-ip:20}") int maxFailuresPerIp,
            @Value("${app.auth.rate-limit.max-failures-per-email:20}") int maxFailuresPerEmail,
            @Value("${app.auth.rate-limit.window-minutes:15}") long windowMinutes,
            @Value("${app.auth.rate-limit.cooldown-minutes:15}") long cooldownMinutes) {
        this(
                maxFailuresPerIpEmail,
                maxFailuresPerIp,
                maxFailuresPerEmail,
                Duration.ofMinutes(Math.max(1, windowMinutes)),
                Duration.ofMinutes(Math.max(1, cooldownMinutes)),
                Clock.systemUTC()
        );
    }

    public LoginRateLimiterService(
            int maxFailuresPerIpEmail,
            int maxFailuresPerIp,
            int maxFailuresPerEmail,
            Duration window,
            Duration cooldown,
            Clock clock) {
        this.maxFailuresPerIpEmail = Math.max(1, maxFailuresPerIpEmail);
        this.maxFailuresPerIp = Math.max(1, maxFailuresPerIp);
        this.maxFailuresPerEmail = Math.max(1, maxFailuresPerEmail);
        this.window = window;
        this.cooldown = cooldown;
        this.clock = clock;
    }

    public void checkAllowed(String clientIp, String email) {
        Instant now = clock.instant();
        String normIp = normalizeIp(clientIp);
        String normEmail = normalizeEmail(email);

        if (isBlocked(ipBuckets, normIp, now)
                || isBlocked(ipEmailBuckets, ipEmailKey(normIp, normEmail), now)
                || isBlocked(emailBuckets, normEmail, now)) {
            throw new TooManyRequestsException(RATE_LIMITED_MESSAGE);
        }
    }

    public void recordFailure(String clientIp, String email) {
        Instant now = clock.instant();
        String normIp = normalizeIp(clientIp);
        String normEmail = normalizeEmail(email);

        addFailure(ipEmailBuckets, ipEmailKey(normIp, normEmail), maxFailuresPerIpEmail, now);
        addFailure(ipBuckets, normIp, maxFailuresPerIp, now);
        addFailure(emailBuckets, normEmail, maxFailuresPerEmail, now);
    }

    public void recordSuccess(String clientIp, String email) {
        String normIp = normalizeIp(clientIp);
        String normEmail = normalizeEmail(email);

        // Clear the per-(IP, email) counter so legitimate users recover immediately,
        // while keeping the IP-wide spray tracker intact.
        ipEmailBuckets.remove(ipEmailKey(normIp, normEmail));
    }

    int getTrackedIpEmailCount() {
        return ipEmailBuckets.size();
    }

    private boolean isBlocked(ConcurrentMap<String, Bucket> map, String key, Instant now) {
        Bucket bucket = map.get(key);
        if (bucket == null) {
            return false;
        }
        synchronized (bucket) {
            pruneLocked(bucket, now);
            if (bucket.blockedUntil != null && now.isBefore(bucket.blockedUntil)) {
                return true;
            }
            if (bucket.blockedUntil != null) {
                bucket.blockedUntil = null;
            }
            if (bucket.failures.isEmpty()) {
                map.remove(key, bucket);
            }
            return false;
        }
    }

    private void addFailure(
            ConcurrentMap<String, Bucket> map,
            String key,
            int maxFailures,
            Instant now) {

        if (map.size() >= MAX_TRACKED_KEYS && !map.containsKey(key)) {
            evictExpired(map, now);
        }
        if (map.size() >= MAX_TRACKED_KEYS && !map.containsKey(key)) {
            // Bounded memory safeguard: skip inserting unbounded attacker keys.
            return;
        }

        Bucket bucket = map.computeIfAbsent(key, ignored -> new Bucket());
        synchronized (bucket) {
            pruneLocked(bucket, now);
            if (bucket.blockedUntil != null && !now.isBefore(bucket.blockedUntil)) {
                bucket.blockedUntil = null;
            }
            bucket.failures.addLast(now);
            if (bucket.failures.size() >= maxFailures) {
                bucket.blockedUntil = now.plus(cooldown);
                bucket.failures.clear();
            }
        }
    }

    private void pruneLocked(Bucket bucket, Instant now) {
        Instant cutoff = now.minus(window);
        while (!bucket.failures.isEmpty() && !bucket.failures.peekFirst().isAfter(cutoff)) {
            bucket.failures.pollFirst();
        }
    }

    private void evictExpired(ConcurrentMap<String, Bucket> map, Instant now) {
        map.entrySet().removeIf(entry -> {
            Bucket bucket = entry.getValue();
            synchronized (bucket) {
                pruneLocked(bucket, now);
                boolean activeBlock = bucket.blockedUntil != null && now.isBefore(bucket.blockedUntil);
                return !activeBlock && bucket.failures.isEmpty();
            }
        });
    }

    private String normalizeIp(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return "unknown";
        }
        return clientIp.trim();
    }

    private String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            return "unknown";
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String ipEmailKey(String normIp, String normEmail) {
        return normIp + "|" + normEmail;
    }

    private static final class Bucket {
        private final Deque<Instant> failures = new ArrayDeque<>();
        private Instant blockedUntil;
    }
}
