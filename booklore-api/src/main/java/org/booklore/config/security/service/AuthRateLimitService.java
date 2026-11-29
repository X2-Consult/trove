package org.booklore.config.security.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.ApiError;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Limits password guessing on every endpoint that takes a password: the web login, and the OPDS,
 * Komga and KOReader logins (each counted separately, by {@link Realm}).
 *
 * <p>Three counters, each over a 15-minute window from the first failure:
 * <ul>
 *   <li>per IP and username, {@value #MAX_ATTEMPTS_PER_IP_AND_USER}: the usual typo case;</li>
 *   <li>per IP, {@value #MAX_ATTEMPTS_PER_IP}, whatever the username: one address guessing at many accounts;</li>
 *   <li>per username, {@value #MAX_ATTEMPTS_PER_USER}, from anywhere: many addresses guessing at one account.</li>
 * </ul>
 * The per-username ceiling is deliberately high so a stranger can't lock someone out of their own
 * account from one address: that address is stopped by the first two counters long before.
 * A successful sign-in clears its IP-and-username and username counters, but not the IP counter,
 * so signing in to one's own account doesn't buy more guesses at someone else's.
 */
@Slf4j
@Service
public class AuthRateLimitService {

    public enum Realm {
        LOGIN("login"),
        OPDS("opds"),
        KOREADER("koreader");

        private final String key;

        Realm(String key) {
            this.key = key;
        }
    }

    static final int MAX_ATTEMPTS_PER_IP_AND_USER = 5;
    static final int MAX_ATTEMPTS_PER_IP = 10;
    static final int MAX_ATTEMPTS_PER_USER = 50;
    static final int MAX_REFRESH_ATTEMPTS = 5;

    private final Cache<String, AtomicInteger> attemptCache;
    private final AuditService auditService;

    public AuthRateLimitService(AuditService auditService) {
        this.auditService = auditService;
        this.attemptCache = Caffeine.newBuilder()
                .maximumSize(50_000)
                .expireAfterWrite(Duration.ofMinutes(15))
                .build();
    }

    // --- Password sign-ins (web login, OPDS/Komga, KOReader) ---

    /** Throws {@code RATE_LIMITED} if this address or this account has had too many failures. */
    public void checkLoginRateLimit(Realm realm, String ip, String username) {
        if (isLoginRateLimited(realm, ip, username)) {
            auditService.log(AuditAction.LOGIN_RATE_LIMITED,
                    "Sign-in rate limited (" + realm.key + ") for IP " + ip + ", username " + normalizeUsername(username));
            throw ApiError.RATE_LIMITED.createException();
        }
    }

    public boolean isLoginRateLimited(Realm realm, String ip, String username) {
        String user = normalizeUsername(username);
        return count(ipUserKey(realm, ip, user)) >= MAX_ATTEMPTS_PER_IP_AND_USER
                || count(ipKey(realm, ip)) >= MAX_ATTEMPTS_PER_IP
                || count(userKey(realm, user)) >= MAX_ATTEMPTS_PER_USER;
    }

    public void recordFailedLogin(Realm realm, String ip, String username) {
        String user = normalizeUsername(username);
        increment(ipUserKey(realm, ip, user));
        increment(ipKey(realm, ip));
        increment(userKey(realm, user));
    }

    public void recordSuccessfulLogin(Realm realm, String ip, String username) {
        String user = normalizeUsername(username);
        attemptCache.invalidate(ipUserKey(realm, ip, user));
        attemptCache.invalidate(userKey(realm, user));
    }

    // --- Refresh token rate limiting ---

    public void checkRefreshRateLimit(String ip) {
        if (count("refresh:" + ip) >= MAX_REFRESH_ATTEMPTS) {
            auditService.log(AuditAction.REFRESH_RATE_LIMITED, "Refresh rate limited for IP: " + ip);
            throw ApiError.RATE_LIMITED.createException();
        }
    }

    public void recordFailedRefreshAttempt(String ip) {
        increment("refresh:" + ip);
    }

    public void resetRefreshAttempts(String ip) {
        attemptCache.invalidate("refresh:" + ip);
    }

    // --- Shared internals ---

    private static String ipUserKey(Realm realm, String ip, String user) {
        return realm.key + ":ip-user:" + ip + "\u0000" + user;
    }

    private static String ipKey(Realm realm, String ip) {
        return realm.key + ":ip:" + ip;
    }

    private static String userKey(Realm realm, String user) {
        return realm.key + ":user:" + user;
    }

    private int count(String key) {
        AtomicInteger attempts = attemptCache.getIfPresent(key);
        return attempts == null ? 0 : attempts.get();
    }

    private void increment(String key) {
        attemptCache.get(key, k -> new AtomicInteger(0)).incrementAndGet();
    }

    private static String normalizeUsername(String username) {
        return username != null ? username.trim().toLowerCase(Locale.ROOT) : "";
    }
}
