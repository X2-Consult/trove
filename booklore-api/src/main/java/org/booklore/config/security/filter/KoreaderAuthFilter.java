package org.booklore.config.security.filter;

import org.booklore.config.security.service.AuthRateLimitService;
import org.booklore.service.koreader.KoreaderPasswords;
import org.booklore.config.security.userdetails.KoreaderUserDetails;
import org.booklore.repository.KoreaderUserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@RequiredArgsConstructor
@Component
@Slf4j
public class KoreaderAuthFilter extends OncePerRequestFilter {

    private final KoreaderUserRepository koreaderUserRepository;
    private final AuthRateLimitService authRateLimitService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {

        String path = request.getRequestURI();
        if (!path.startsWith("/api/koreader/")) {
            chain.doFilter(request, response);
            return;
        }

        String username = request.getHeader("x-auth-user");
        String key = request.getHeader("x-auth-key");

        if (username != null && key != null) {
            // KOReader sends the password (as its MD5) on every request; rate limit the guesses
            // like any other sign-in.
            String ip = request.getRemoteAddr();
            if (authRateLimitService.isLoginRateLimited(AuthRateLimitService.Realm.KOREADER, ip, username)) {
                response.setHeader("Retry-After", "900");
                response.sendError(429, "Too many failed login attempts. Please try again later.");
                return;
            }
            var match = koreaderUserRepository.findByUsername(username)
                    .filter(user -> KoreaderPasswords.md5Matches(user.getPasswordMD5(), key));
            if (match.isPresent()) {
                var user = match.get();
                Long bookLoreUserId = null;
                if (user.getBookLoreUser() != null) {
                    bookLoreUserId = user.getBookLoreUser().getId();
                }

                UserDetails userDetails = new KoreaderUserDetails(
                        user.getUsername(),
                        user.getPasswordMD5(),
                        user.isSyncEnabled(),
                        user.isSyncWithBookloreReader(),
                        bookLoreUserId,
                        List.of(new SimpleGrantedAuthority("ROLE_USER"))
                );

                UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());

                SecurityContextHolder.getContext().setAuthentication(auth);
                authRateLimitService.recordSuccessfulLogin(AuthRateLimitService.Realm.KOREADER, ip, username);
            } else {
                // Unknown user and wrong password look the same to the client, and count the same.
                log.warn("KOReader auth failed for a request from {}", ip);
                authRateLimitService.recordFailedLogin(AuthRateLimitService.Realm.KOREADER, ip, username);
            }
        } else {
            log.warn("Missing KOReader headers");
        }

        chain.doFilter(request, response);
    }
}