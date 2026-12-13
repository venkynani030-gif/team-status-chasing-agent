package com.pulse.statusagent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pulse.statusagent.events.EventStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class TeamsAccountLinkService {
    private static final Duration LINK_CODE_LIFETIME = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final EventStream events;
    private final String tenantId;
    private final boolean botFrameworkEnabled;

    public TeamsAccountLinkService(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            EventStream events,
            @Value("${app.teams.tenant-id:}") String tenantId,
            @Value("${app.teams.transport:simulator}") String transport) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.events = events;
        this.tenantId = tenantId == null ? "" : tenantId.trim();
        this.botFrameworkEnabled = "botframework".equalsIgnoreCase(transport);
    }

    @Transactional
    public Map<String, Object> createLinkCode(long userId) {
        if (!botFrameworkEnabled) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Real Teams linking is disabled. Set TEAMS_TRANSPORT=botframework and restart the backend.");
        }
        byte[] randomCode = new byte[24];
        RANDOM.nextBytes(randomCode);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(randomCode);
        jdbc.update("DELETE FROM teams_link_codes WHERE user_id=? AND consumed_at IS NULL", userId);
        jdbc.update("DELETE FROM teams_link_codes WHERE expires_at < now() - interval '1 day' OR consumed_at < now() - interval '1 day'");
        Instant expiresAt = Instant.now().plus(LINK_CODE_LIFETIME);
        jdbc.update("INSERT INTO teams_link_codes(token_hash,user_id,expires_at) VALUES(?,?,?)",
                sha256(code), userId, expiresAt.atOffset(ZoneOffset.UTC));
        return Map.of("code", code, "expiresAt", expiresAt.toString(), "expiresInMinutes", LINK_CODE_LIFETIME.toMinutes());
    }

    public Map<String, Object> linkStatus(long userId) {
        boolean linked = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT teams_aad_object_id IS NOT NULL AND teams_tenant_id IS NOT NULL FROM users WHERE id=?",
                Boolean.class, userId));
        return Map.of("enabled", botFrameworkEnabled, "linked", linked);
    }

    @Transactional
    public String linkFromActivity(String code, String aadObjectId, String activityTenantId, JsonNode activity) {
        if (code == null || !code.matches("[A-Za-z0-9_-]{30,50}")) return null;
        if (aadObjectId == null || aadObjectId.isBlank()
                || activityTenantId == null || activityTenantId.isBlank()
                || aadObjectId.length() > 128 || activityTenantId.length() > 128
                || tenantId.isBlank() || !tenantId.equalsIgnoreCase(activityTenantId)) {
            return null;
        }
        aadObjectId = aadObjectId.toLowerCase(java.util.Locale.ROOT);
        activityTenantId = activityTenantId.toLowerCase(java.util.Locale.ROOT);

        String codeHash = sha256(code);
        List<Map<String, Object>> codes = jdbc.queryForList("""
                SELECT c.user_id,u.display_name,u.teams_aad_object_id,u.teams_tenant_id
                FROM teams_link_codes c JOIN users u ON u.id=c.user_id
                WHERE c.token_hash=? AND c.consumed_at IS NULL AND c.expires_at>now()
                FOR UPDATE OF c
                """, codeHash);
        if (codes.isEmpty()) return null;

        Map<String, Object> account = codes.getFirst();
        long userId = ((Number) account.get("user_id")).longValue();
        List<Long> otherOwners = jdbc.query("""
                SELECT id FROM users
                WHERE teams_tenant_id=? AND teams_aad_object_id=? AND id<>?
                """, (rs, row) -> rs.getLong(1), activityTenantId, aadObjectId, userId);
        if (!otherOwners.isEmpty()) {
            return null;
        }
        String existingAadId = (String) account.get("teams_aad_object_id");
        String existingTenantId = (String) account.get("teams_tenant_id");
        if (existingAadId != null && (!existingAadId.equals(aadObjectId)
                || !activityTenantId.equals(existingTenantId))) {
            return null;
        }

        String conversationReference = conversationReference(activity, activityTenantId);
        jdbc.update("""
                UPDATE users
                SET teams_aad_object_id=?,teams_tenant_id=?,teams_conversation_ref=?
                WHERE id=?
                """, aadObjectId, activityTenantId, conversationReference, userId);
        jdbc.update("UPDATE teams_link_codes SET consumed_at=now() WHERE token_hash=?", codeHash);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    events.publish("teams-linked");
                }
            });
        } else {
            events.publish("teams-linked");
        }
        return (String) account.get("display_name");
    }

    private String conversationReference(JsonNode activity, String activityTenantId) {
        ObjectNode conversation = activity.path("conversation").deepCopy();
        if (!conversation.hasNonNull("tenantId")) conversation.put("tenantId", activityTenantId);

        ObjectNode reference = objectMapper.createObjectNode();
        reference.put("serviceUrl", activity.path("serviceUrl").asText());
        reference.put("channelId", "msteams");
        reference.set("conversation", conversation);
        reference.set("bot", activity.path("recipient").deepCopy());
        reference.set("user", activity.path("from").deepCopy());
        try {
            return objectMapper.writeValueAsString(reference);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not save Teams conversation reference", exception);
        }
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
