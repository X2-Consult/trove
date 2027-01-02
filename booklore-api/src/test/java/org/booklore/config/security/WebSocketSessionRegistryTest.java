package org.booklore.config.security;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WebSocketSessionRegistryTest {

    private final WebSocketSessionRegistry registry = new WebSocketSessionRegistry();
    private final WebSocketHandler handler = registry.decorate(mock(WebSocketHandler.class));

    private WebSocketSession open(String id, Long userId, Instant issuedAt) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(WebSocketSessionRegistry.USER_ID_ATTRIBUTE, userId);
        attributes.put(WebSocketSessionRegistry.TOKEN_ISSUED_AT_ATTRIBUTE, issuedAt);
        when(session.getId()).thenReturn(id);
        when(session.getAttributes()).thenReturn(attributes);
        handler.afterConnectionEstablished(session);
        return session;
    }

    @Test
    void closesOnlyTheUsersSessionsOpenedWithAnOlderToken() throws Exception {
        Instant changedAt = Instant.parse("2026-11-30T10:00:00.500Z");
        WebSocketSession stale = open("a", 7L, Instant.parse("2026-11-30T09:00:00Z"));
        WebSocketSession sameSecond = open("b", 7L, Instant.parse("2026-11-30T10:00:00Z"));
        WebSocketSession someoneElse = open("c", 8L, Instant.parse("2026-11-30T09:00:00Z"));

        int closed = registry.closeSessionsIssuedBefore(7L, changedAt);

        assertThat(closed).isEqualTo(1);
        verify(stale).close(WebSocketSessionRegistry.CREDENTIALS_CHANGED);
        verify(sameSecond, never()).close(any());
        verify(someoneElse, never()).close(any());
    }

    @Test
    void forgetsClosedSessions() throws Exception {
        WebSocketSession session = open("a", 7L, Instant.parse("2026-11-30T09:00:00Z"));
        handler.afterConnectionClosed(session, org.springframework.web.socket.CloseStatus.NORMAL);

        assertThat(registry.closeSessionsIssuedBefore(7L, Instant.now())).isZero();
    }
}
