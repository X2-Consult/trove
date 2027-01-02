package org.booklore.config.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the open WebSocket sessions, so a password change can close the ones that were opened with
 * a token from before it. The token is checked once, when the STOMP session connects
 * ({@link org.booklore.config.security.interceptor.WebSocketAuthInterceptor}); without this, a
 * socket opened with a stolen token would go on receiving the user's messages after the change.
 * The web app reconnects on its own, with whatever token it holds by then.
 */
@Slf4j
@Component
public class WebSocketSessionRegistry implements WebSocketHandlerDecoratorFactory {

    /** Session attributes set on STOMP CONNECT: whose token it was, and when it was issued. */
    public static final String USER_ID_ATTRIBUTE = WebSocketSessionRegistry.class.getName() + ".userId";
    public static final String TOKEN_ISSUED_AT_ATTRIBUTE = WebSocketSessionRegistry.class.getName() + ".tokenIssuedAt";

    static final CloseStatus CREDENTIALS_CHANGED = new CloseStatus(4001, "Credentials changed");

    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    @Override
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sessions.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
                sessions.remove(session.getId());
                super.afterConnectionClosed(session, closeStatus);
            }
        };
    }

    /** Closes the user's sessions whose token was issued before {@code changedAt} (whole seconds, as JWTs are). */
    public int closeSessionsIssuedBefore(Long userId, Instant changedAt) {
        if (userId == null || changedAt == null) {
            return 0;
        }
        Instant cutoff = changedAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        int closed = 0;
        for (WebSocketSession session : sessions.values()) {
            Object owner = session.getAttributes().get(USER_ID_ATTRIBUTE);
            Object issuedAt = session.getAttributes().get(TOKEN_ISSUED_AT_ATTRIBUTE);
            boolean stale = !(issuedAt instanceof Instant i) || i.isBefore(cutoff);
            if (userId.equals(owner) && stale) {
                try {
                    session.close(CREDENTIALS_CHANGED);
                    closed++;
                } catch (IOException e) {
                    log.debug("Couldn't close WebSocket session {}: {}", session.getId(), e.getMessage());
                }
            }
        }
        return closed;
    }
}
