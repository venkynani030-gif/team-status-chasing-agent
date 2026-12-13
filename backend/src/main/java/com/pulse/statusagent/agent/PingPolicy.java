package com.pulse.statusagent.agent;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

@Component
public class PingPolicy {
    public Duration interval(String priority, boolean demoMode) {
        if (demoMode) return Duration.ofMinutes("P1".equals(priority) ? 1 : 2);
        return switch (priority) {
            case "P1" -> Duration.ofMinutes(45);
            case "P2" -> Duration.ofHours(8);
            case "P3" -> Duration.ofHours(24);
            default -> Duration.ofDays(7);
        };
    }

    public Duration escalationDelay(String priority, boolean demoMode) {
        if (demoMode) return Duration.ofMinutes("P1".equals(priority) ? 2 : 5);
        return switch (priority) {
            case "P1" -> Duration.ofMinutes(15);
            case "P2" -> Duration.ofHours(8);
            case "P3" -> Duration.ZERO;
            default -> Duration.ZERO;
        };
    }

    public boolean shouldEscalate(String priority, Instant pingedAt, Instant now, boolean demoMode) {
        Duration delay = escalationDelay(priority, demoMode);
        return !delay.isZero() && !now.isBefore(pingedAt.plus(delay));
    }
}
