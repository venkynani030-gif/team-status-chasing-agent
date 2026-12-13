package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulse.statusagent.events.EventStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class TeamsAccountLinkServiceTest {
    @Test
    void storesOnlyHashOfSingleUseLinkCode() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService service = new TeamsAccountLinkService(
                jdbc, new ObjectMapper(), mock(EventStream.class), "tenant-1", "botframework");

        var link = service.createLinkCode(17L);
        String code = (String) link.get("code");
        assertEquals(32, code.length());
        assertTrue(code.matches("[A-Za-z0-9_-]+"));
        assertTrue(Instant.parse((String) link.get("expiresAt")).isAfter(Instant.now()));
        assertEquals(10L, link.get("expiresInMinutes"));

        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(eq("INSERT INTO teams_link_codes(token_hash,user_id,expires_at) VALUES(?,?,?)"),
                args.capture());
        String storedHash = (String) args.getValue()[0];
        String expectedHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expectedHash, storedHash);
        assertFalse(code.equals(storedHash));
    }

    @Test
    void refusesToCreateLinkCodesWhenRealTeamsTransportIsDisabled() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService service = new TeamsAccountLinkService(
                jdbc, new ObjectMapper(), mock(EventStream.class), "tenant-1", "simulator");

        assertThrows(ResponseStatusException.class, () -> service.createLinkCode(17L));
        verifyNoInteractions(jdbc);
    }

    @Test
    void rejectsLinkCodeFromAnotherTenantBeforeDatabaseLookup() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService service = new TeamsAccountLinkService(
                jdbc, new ObjectMapper(), mock(EventStream.class), "tenant-1", "botframework");

        assertNull(service.linkFromActivity("A".repeat(32), "aad-user-1", "other-tenant",
                new ObjectMapper().readTree("{}")));
        verifyNoInteractions(jdbc);
    }
}
