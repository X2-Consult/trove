package org.booklore.config.security.service;

import org.booklore.exception.APIException;
import org.booklore.service.audit.AuditService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class AuthRateLimitServiceTest {

    private static final AuthRateLimitService.Realm LOGIN = AuthRateLimitService.Realm.LOGIN;

    private final AuthRateLimitService service = new AuthRateLimitService(mock(AuditService.class));

    private void fail(String ip, String user, int times) {
        for (int i = 0; i < times; i++) {
            service.recordFailedLogin(LOGIN, ip, user);
        }
    }

    @Test
    void fiveWrongPasswordsFromOneAddressStopThatAddressForThatAccount() {
        fail("1.1.1.1", "alice", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);

        assertThatThrownBy(() -> service.checkLoginRateLimit(LOGIN, "1.1.1.1", "alice"))
                .isInstanceOf(APIException.class);
    }

    @Test
    void aStrangerCannotLockTheOwnerOutOfTheirAccount() {
        // The attacker's own address is stopped long before the per-account ceiling...
        fail("6.6.6.6", "admin", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);
        assertThat(service.isLoginRateLimited(LOGIN, "6.6.6.6", "admin")).isTrue();

        // ...so the owner signing in from elsewhere is unaffected.
        assertThat(service.isLoginRateLimited(LOGIN, "10.0.0.2", "admin")).isFalse();
    }

    @Test
    void oneAddressGuessingAtManyAccountsIsStopped() {
        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_IP; i++) {
            service.recordFailedLogin(LOGIN, "6.6.6.6", "user" + i);
        }

        assertThat(service.isLoginRateLimited(LOGIN, "6.6.6.6", "someone-new")).isTrue();
    }

    @Test
    void manyAddressesGuessingAtOneAccountAreStopped() {
        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_USER; i++) {
            service.recordFailedLogin(LOGIN, "10.1." + (i / 250) + "." + (i % 250), "admin");
        }

        assertThat(service.isLoginRateLimited(LOGIN, "10.9.9.9", "admin")).isTrue();
    }

    @Test
    void signingInToYourOwnAccountDoesNotBuyMoreGuessesElsewhere() {
        fail("6.6.6.6", "victim", 4);
        fail("6.6.6.6", "other", 4);
        service.recordSuccessfulLogin(LOGIN, "6.6.6.6", "attacker");
        fail("6.6.6.6", "victim", 2);

        assertThat(service.isLoginRateLimited(LOGIN, "6.6.6.6", "victim")).isTrue();
    }

    @Test
    void usernamesAreComparedCaseInsensitively() {
        fail("1.1.1.1", "Alice", AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER);

        assertThat(service.isLoginRateLimited(LOGIN, "1.1.1.1", " alice ")).isTrue();
    }

    @Test
    void realmsAreCountedSeparately() {
        fail("1.1.1.1", "alice", AuthRateLimitService.MAX_ATTEMPTS_PER_IP);

        assertThat(service.isLoginRateLimited(AuthRateLimitService.Realm.OPDS, "1.1.1.1", "alice")).isFalse();
    }
}
