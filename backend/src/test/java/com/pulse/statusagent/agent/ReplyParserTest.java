package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;

class ReplyParserTest {
    private final ReplyParser parser = new ReplyParser("", RestClient.builder(), new ObjectMapper());

    @Test
    void mapsBlockerAndEtaFromFreeText() {
        var result = parser.parse("Blocked, waiting on test data. ETA 2026-12-15");

        assertEquals("BLOCKED", result.status());
        assertTrue(result.blocker().contains("waiting on test data"));
        assertEquals("2026-12-15", result.eta().toString());
        assertEquals(0.72, result.confidence());
    }

    @Test
    void recognizesCompletedAndInProgressReplies() {
        assertEquals("COMPLETED", parser.parse("Done, shipped").status());
        assertEquals("IN_PROGRESS", parser.parse("I am working on it").status());
        assertEquals("ON_HOLD", parser.parse("Need more time").status());
    }

    @Test
    void extractsProgressAndDoesNotTreatPartialCompletionAsDone() {
        var result = parser.parse("Google Pay is 60% completed; working on the integration flow.");

        assertEquals("IN_PROGRESS", result.status());
        assertEquals(60, result.progressPercent());
        assertEquals(60, parser.parse("Progress is 60 percent").progressPercent());
        assertNull(parser.parse("Progress is 20.5%").progressPercent());
        assertEquals("IN_PROGRESS", parser.parse("Not blocked; still working on it").status());
    }

    @Test
    void asksForClarificationWhenReplyHasNoStatusOrProgress() {
        var result = parser.parse("No changes this week.");

        assertNull(result.status());
        assertTrue(result.confidence() < 0.6);
    }

    @Test
    void recognizesTrackerStatusesAndRelativeEta() {
        assertEquals("IN_PROGRESS", parser.parse("DANNIUK-184 is in UAT.").status());
        assertNotNull(parser.parse("Expected to complete by next Friday.").eta());
    }

    @Test
    void rejectsBlankReplies() {
        assertThrows(IllegalArgumentException.class, () -> parser.parse("  "));
    }
}
