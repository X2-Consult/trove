package org.booklore.config.security.service;

import org.booklore.exception.APIException;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AuthRateLimitServiceTest {

    private static final AuthRateLimitService.Realm LOGIN = AuthRateLimitService.Realm.LOGIN;

    private final AuditService auditService = mock(AuditService.class);
    private final AuthRateLimitService service = new AuthRateLimitService(auditService);

    private void fail(String ip, String user, int times) {
        for (int i = 0; i < times; i++) {
            service.begin(LOGIN, ip, user, "guess-" + user + "-" + i + "-" + System.nanoTime()).failed();
        }
    }

    private boolean refused(String ip, String user) {
        return service.begin(LOGIN, ip, user, "probe-" + System.nanoTime()).isRefused();
    }

    @Test
    void fiveWrongPasswordsFromOneAddressStopThatAddressForThatAccount() {
        fail("1.1.1.1", "alice", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);

        assertThatThrownBy(() -> service.beginOrThrow(LOGIN, "1.1.1.1", "alice", "another"))
                .isInstanceOf(APIException.class);
        assertThat(refused("1.1.1.2", "alice")).isFalse();
    }

    @Test
    void parallelGuessesCannotAllSlipPastTheLimit() throws Exception {
        int threads = 64;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                var attempt = service.begin(LOGIN, "6.6.6.6", "reader", "guess-" + n);
                if (!attempt.isRefused()) {
                    allowed.incrementAndGet();
                    // Every request is in flight before any failure is reported.
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();

        // Never more than the limit. (Briefly fewer is possible: racing attempts each hold a place in the
        // per-address count until they're refused.)
        assertThat(allowed.get()).isBetween(1, AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);
    }

    @Test
    void aStrangerCannotLockTheOwnerOutOfTheirAccount() {
        fail("6.6.6.6", "admin", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);
        assertThat(refused("6.6.6.6", "admin")).isTrue();

        assertThat(refused("10.0.0.2", "admin")).isFalse();
    }

    @Test
    void refusedAttemptsDoNotCountTowardsTheAccountLimit() {
        fail("6.6.6.6", "admin", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);
        for (int i = 0; i < 200; i++) {
            refused("6.6.6.6", "admin");
        }

        assertThat(refused("10.0.0.2", "admin")).isFalse();
    }

    @Test
    void manyAddressesGuessingAtOneAccountAreStopped_butNotAtTheOwnersKnownAddress() {
        service.begin(LOGIN, "10.9.9.9", "admin", "right").succeeded();
        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_USER; i++) {
            service.begin(LOGIN, "203.0." + (i / 250) + "." + (i % 250), "admin", "guess-" + i).failed();
        }

        assertThat(refused("198.51.100.7", "admin")).isTrue();
        assertThat(refused("10.9.9.9", "admin")).isFalse();
    }

    @Test
    void theOwnersSuccessfulLoginsDoNotResetOthersGuesses() {
        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_USER - 1; i++) {
            service.begin(LOGIN, "203.0.0." + i, "reader", "guess-" + i).failed();
        }
        service.begin(LOGIN, "10.9.9.9", "reader", "right").succeeded();
        service.begin(LOGIN, "203.0.1.1", "reader", "guess-last").failed();

        assertThat(refused("203.0.1.2", "reader")).isTrue();
    }

    @Test
    void oneAddressGuessingAtManyAccountsIsStopped() {
        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_IP; i++) {
            service.begin(LOGIN, "6.6.6.6", "user" + i, "guess").failed();
        }

        assertThat(refused("6.6.6.6", "someone-new")).isTrue();
    }

    @Test
    void signingInToYourOwnAccountDoesNotBuyMoreGuessesElsewhere() {
        fail("6.6.6.6", "a", 3);
        fail("6.6.6.6", "b", 3);
        fail("6.6.6.6", "c", 3);
        service.begin(LOGIN, "6.6.6.6", "attacker", "right").succeeded();
        fail("6.6.6.6", "d", 1);

        // Ten failures from the address in all: the success in between didn't reset its count.
        assertThat(refused("6.6.6.6", "e")).isTrue();
    }

    @Test
    void theSameWrongPasswordRepeatedCountsOnce() {
        // An e-reader stuck on an old password, retrying, or a page of thumbnails each carrying it.
        for (int i = 0; i < 40; i++) {
            var attempt = service.begin(AuthRateLimitService.Realm.OPDS, "192.168.1.20", "tablet-user", "old-password");
            assertThat(attempt.isRefused()).isFalse();
            attempt.failed();
        }

        // Others behind the same address can still sign in.
        assertThat(service.begin(AuthRateLimitService.Realm.OPDS, "192.168.1.20", "someone-else", "theirs").isRefused()).isFalse();
    }

    @Test
    void repeatsOfAKnownWrongPasswordHaveABudgetOfTheirOwn() {
        service.begin(AuthRateLimitService.Realm.OPDS, "6.6.6.6", "reader", "wrong").failed();
        int allowed = 0;
        for (int i = 0; i < AuthRateLimitService.MAX_REPEATS_PER_IP + 50; i++) {
            var attempt = service.begin(AuthRateLimitService.Realm.OPDS, "6.6.6.6", "reader", "wrong");
            if (!attempt.isRefused()) {
                allowed++;
                attempt.failed();
            }
        }

        assertThat(allowed).isEqualTo(AuthRateLimitService.MAX_REPEATS_PER_IP);
    }

    @Test
    void parallelRequestsWithTheRightPasswordAreNeverLimited() {
        for (int i = 0; i < 500; i++) {
            var first = service.begin(AuthRateLimitService.Realm.OPDS, "192.168.1.20", "reader", "right");
            var second = service.begin(AuthRateLimitService.Realm.OPDS, "192.168.1.20", "reader", "right");
            assertThat(first.isRefused()).isFalse();
            assertThat(second.isRefused()).isFalse();
            second.succeeded();
            first.succeeded();
        }
    }

    @Test
    void anIpv6ClientCountsAsItsSlash64() {
        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER; i++) {
            service.begin(LOGIN, "2001:db8:1:2::" + Integer.toHexString(i + 1), "admin", "guess-" + i).failed();
        }

        assertThat(refused("2001:db8:1:2:ffff::9", "admin")).isTrue();
        assertThat(refused("2001:db8:1:3::1", "admin")).isFalse();
        assertThat(AuthRateLimitService.addressKey("2001:db8:1:2::1"))
                .isEqualTo(AuthRateLimitService.addressKey("2001:0db8:0001:0002:abcd::5"));
        assertThat(AuthRateLimitService.addressKey("::ffff:10.0.0.1")).isEqualTo("10.0.0.1");
    }

    @Test
    void aNameMadeOfHexDigitsIsHashedNotLookedUp() {
        // Fits the address pattern, but isn't an address: it's keyed by its hash, with no DNS lookup.
        assertThat(AuthRateLimitService.addressKey("dead.beef.cafe")).startsWith("h:");
        assertThat(AuthRateLimitService.addressKey("cafe")).startsWith("h:");
        assertThat(AuthRateLimitService.addressKey("10.0.0.1")).isEqualTo("10.0.0.1");
    }

    @Test
    void hugeUsernamesAreNotKeptVerbatim() {
        String huge = "x".repeat(1_000_000);
        service.begin(LOGIN, "1.1.1.1", huge, "guess").failed();

        assertThat(AuthRateLimitService.loggableUsername(huge)).hasSizeLessThan(100);
        assertThat(AuthRateLimitService.addressKey("not an address " + huge)).hasSizeLessThan(100);
    }

    @Test
    void usernamesAreComparedCaseInsensitively() {
        fail("1.1.1.1", "Alice", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);

        assertThat(refused("1.1.1.1", " alice ")).isTrue();
    }

    @Test
    void realmsAreCountedSeparately() {
        fail("1.1.1.1", "alice", AuthRateLimitService.MAX_ATTEMPTS_PER_IP);

        assertThat(service.begin(AuthRateLimitService.Realm.OPDS, "1.1.1.1", "alice", "x").isRefused()).isFalse();
    }

    @Test
    void anAbandonedAttemptDoesNotCount() {
        for (int i = 0; i < 20; i++) {
            service.begin(LOGIN, "1.1.1.1", "alice", "p" + i).abandoned();
        }

        assertThat(refused("1.1.1.1", "alice")).isFalse();
    }

    @Test
    void refusalsAreAuditedOncePerAddressAndWindow() {
        fail("6.6.6.6", "admin", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);
        for (int i = 0; i < 25; i++) {
            refused("6.6.6.6", "admin");
        }

        verify(auditService, times(1)).log(eq(AuditAction.LOGIN_RATE_LIMITED), anyString());
    }
}
