package org.booklore.config.security.service;

import jakarta.servlet.http.HttpServletRequest;
import org.booklore.util.RequestUtils;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

/**
 * Puts the shared sign-in rate limit ({@link AuthRateLimitService}) in front of a password-checking
 * provider, for HTTP Basic logins (OPDS, the Komga API) that never go through the web login.
 * Without it, anything that can reach those endpoints can guess passwords as fast as it likes.
 */
public class RateLimitedAuthenticationProvider implements AuthenticationProvider {

    /** Thrown instead of checking the password while the caller is rate limited. */
    public static class RateLimitedException extends AuthenticationException {
        public RateLimitedException() {
            super("Too many failed login attempts. Please try again later.");
        }
    }

    private final AuthenticationProvider delegate;
    private final AuthRateLimitService rateLimitService;
    private final AuthRateLimitService.Realm realm;

    public RateLimitedAuthenticationProvider(AuthenticationProvider delegate, AuthRateLimitService rateLimitService,
                                             AuthRateLimitService.Realm realm) {
        this.delegate = delegate;
        this.rateLimitService = rateLimitService;
        this.realm = realm;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        Object credentials = authentication.getCredentials();
        AuthRateLimitService.Attempt attempt = rateLimitService.begin(realm, clientIp(), authentication.getName(),
                credentials == null ? null : credentials.toString());
        if (attempt.isRefused()) {
            throw new RateLimitedException();
        }
        try {
            Authentication result = delegate.authenticate(authentication);
            if (result != null && result.isAuthenticated()) {
                attempt.succeeded();
            } else {
                attempt.failed();
            }
            return result;
        } catch (BadCredentialsException e) {
            // DaoAuthenticationProvider reports unknown users as bad credentials too, so both count.
            attempt.failed();
            throw e;
        } catch (AuthenticationException e) {
            // Disabled or locked accounts and the like: not a password guess, so it doesn't count.
            attempt.abandoned();
            throw e;
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return delegate.supports(authentication);
    }

    private static String clientIp() {
        try {
            HttpServletRequest request = RequestUtils.getCurrentRequest();
            return request.getRemoteAddr();
        } catch (IllegalStateException e) {
            return "unknown";
        }
    }
}
