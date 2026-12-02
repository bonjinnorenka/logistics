package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Telling a chunk reload apart from a server restart.
 *
 * <p>Only the identity of the running server separates them, so these tests use two placeholder
 * session tokens: the same token is a reload, a different one is a restart.
 */
@DisplayName("Remote order sessions")
class RemoteOrderSessionsTest {

    private final Object session = new Object();
    private final UUID orderId = UUID.randomUUID();

    @BeforeEach
    @AfterEach
    void clear() {
        RemoteOrderSessions.resetForTests();
    }

    @Test
    @DisplayName("an id placed this session is recognised after a chunk reload")
    void sameSession_knowsTheOrder() {
        RemoteOrderSessions.remember(session, orderId);

        assertThat(RemoteOrderSessions.isFromThisSession(session, orderId)).isTrue();
        assertThat(RemoteOrderSessions.rememberedCount(session)).isEqualTo(1);
    }

    @Test
    @DisplayName("a different server session forgets every earlier id")
    void newSession_forgetsEarlierIds() {
        RemoteOrderSessions.remember(session, orderId);

        Object restarted = new Object();

        assertThat(RemoteOrderSessions.isFromThisSession(restarted, orderId)).isFalse();
        assertThat(RemoteOrderSessions.rememberedCount(restarted)).isZero();
    }

    @Test
    @DisplayName("an order with no network id is never current")
    void nullOrderId_isNeverCurrent() {
        RemoteOrderSessions.remember(session, orderId);

        assertThat(RemoteOrderSessions.isFromThisSession(session, null)).isFalse();
    }
}
