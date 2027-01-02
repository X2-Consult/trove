package org.booklore.config.security.interceptor;

import org.booklore.config.security.JwtUtils;
import org.booklore.config.security.WebSocketSessionRegistry;
import org.booklore.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 99)
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private final JwtUtils jwtUtils;
    private final UserRepository userRepository;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
            List<String> authHeaders = accessor.getNativeHeader("Authorization");

            if (authHeaders == null || authHeaders.isEmpty()) {
                log.debug("WebSocket connection rejected: No Authorization header");
                throw new IllegalArgumentException("Missing Authorization header");
            }

            String token = authHeaders.getFirst().replace("Bearer ", "");
            Authentication auth = authenticateToken(token);

            if (auth == null) {
                log.debug("WebSocket connection rejected: Invalid token");
                throw new IllegalArgumentException("Invalid Authorization token");
            }

            accessor.setUser(auth);
            rememberToken(accessor, token);
            log.debug("WebSocket authentication successful for user: {}", auth.getName());
        }

        return message;
    }

    /** Records whose token opened the session and when it was issued, for WebSocketSessionRegistry. */
    private void rememberToken(StompHeaderAccessor accessor, String token) {
        var attributes = accessor.getSessionAttributes();
        if (attributes == null) {
            return;
        }
        try {
            var claims = jwtUtils.extractClaims(token);
            attributes.put(WebSocketSessionRegistry.USER_ID_ATTRIBUTE, jwtUtils.extractUserId(token));
            if (claims.getIssuedAt() != null) {
                attributes.put(WebSocketSessionRegistry.TOKEN_ISSUED_AT_ATTRIBUTE, claims.getIssuedAt().toInstant());
            }
        } catch (RuntimeException e) {
            log.debug("Couldn't record the WebSocket session's token: {}", e.getMessage());
        }
    }

    private Authentication authenticateToken(String token) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        try {
            if (jwtUtils.validateAccessToken(token)) {
                // Same checks as an HTTP request: the user still exists and the token wasn't issued
                // before a password change. The principal stays the username, which is what the
                // per-user message destinations are keyed on.
                var user = userRepository.findById(jwtUtils.extractUserId(token)).orElse(null);
                if (user == null) {
                    return null;
                }
                jwtUtils.requireIssuedAfterCredentialChange(token, user);
                return new UsernamePasswordAuthenticationToken(user.getUsername(), null, null);
            }
        } catch (Exception e) {
            log.debug("Token authentication failed", e);
        }
        return null;
    }
}
