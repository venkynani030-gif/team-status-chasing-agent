package com.pulse.statusagent.agent;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class PingPolicyTest {
    private final PingPolicy policy = new PingPolicy();

    @Test
    void demoModeCompressesP1CadenceAndEscalation() {
        assertEquals(60, policy.interval("P1", true).toSeconds());
        assertEquals(120, policy.escalationDelay("P1", true).toSeconds());
        Instant sentAt = Instant.parse("2026-01-01T10:00:00Z");
        assertFalse(policy.shouldEscalate("P1", sentAt, sentAt.plusSeconds(119), true));
        assertTrue(policy.shouldEscalate("P1", sentAt, sentAt.plusSeconds(120), true));
    }

    @Test
    void productionPolicyDoesNotEscalateLowPriorityTasks() {
        assertEquals(7 * 24 * 60, policy.interval("P4", false).toMinutes());
        assertTrue(policy.escalationDelay("P4", false).isZero());
        assertFalse(policy.shouldEscalate("P4", Instant.EPOCH, Instant.now(), false));
    }
}
