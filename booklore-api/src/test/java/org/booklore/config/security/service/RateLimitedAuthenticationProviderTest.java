package org.booklore.config.security.service;

import org.booklore.service.audit.AuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RateLimitedAuthenticationProviderTest {

    private final AuthenticationProvider delegate = mock(AuthenticationProvider.class);
    private final AuthRateLimitService rateLimits = new AuthRateLimitService(mock(AuditService.class));
    private final RateLimitedAuthenticationProvider provider =
            new RateLimitedAuthenticationProvider(delegate, rateLimits, AuthRateLimitService.Realm.OPDS);

    @BeforeEach
    void setUp() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("6.6.6.6");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void stopsCheckingPasswordsAfterTooManyWrongOnes() {
        when(delegate.authenticate(any())).thenThrow(new BadCredentialsException("Bad credentials"));

        for (int i = 0; i < AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER; i++) {
            var guess = new UsernamePasswordAuthenticationToken("reader", "guess-" + i);
            assertThatThrownBy(() -> provider.authenticate(guess)).isInstanceOf(BadCredentialsException.class);
        }

        assertThatThrownBy(() -> provider.authenticate(new UsernamePasswordAuthenticationToken("reader", "next-guess")))
                .isInstanceOf(RateLimitedAuthenticationProvider.RateLimitedException.class);
        verify(delegate, times(AuthRateLimitService.MAX_ATTEMPTS_PER_IP_AND_USER)).authenticate(any());
    }

    @Test
    void successfulSignInPassesThrough() {
        var ok = new UsernamePasswordAuthenticationToken("reader", null, List.of());
        when(delegate.authenticate(any())).thenReturn(ok);

        assertThat(provider.authenticate(new UsernamePasswordAuthenticationToken("reader", "right"))).isSameAs(ok);
    }
}
