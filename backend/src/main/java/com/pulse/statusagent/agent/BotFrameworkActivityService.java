package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class BotFrameworkActivityService {
    private static final Pattern LINK_COMMAND = Pattern.compile("(?i)^/?link(?:\\s+([A-Za-z0-9_-]+))?\\s*$");
    private static final Pattern HELP_COMMAND = Pattern.compile(
            "(?i)^/?help\\s+([A-Z][A-Z0-9]+-\\d+)\\s+(.+)$");

    private final JdbcTemplate jdbc;
    private final TeamsAccountLinkService links;
    private final AgentService agent;

    public BotFrameworkActivityService(JdbcTemplate jdbc, TeamsAccountLinkService links, AgentService agent) {
        this.jdbc = jdbc;
        this.links = links;
        this.agent = agent;
    }

    @Transactional
    public String process(JsonNode activity) {
        return process(activity, false);
    }

    @Transactional
    public String processChannel(JsonNode activity) {
        return process(activity, true);
    }

    private String process(JsonNode activity, boolean channelContext) {
        String activityId = required(activity, "id");
        String aadObjectId = required(activity.path("from"), "aadObjectId");
        required(activity.path("from"), "id");
        required(activity.path("recipient"), "id");
        required(activity.path("conversation"), "id");
        required(activity, "serviceUrl");
        String tenantId = activity.path("conversation").path("tenantId").asText("");
        if (tenantId.isBlank()) tenantId = activity.path("channelData").path("tenant").path("id").asText("");
        if (activityId.length() > 256 || aadObjectId.length() > 128 || tenantId.isBlank() || tenantId.length() > 128) {
            throw new IllegalArgumentException("Teams activity identity is invalid");
        }
        aadObjectId = aadObjectId.toLowerCase(java.util.Locale.ROOT);
        tenantId = tenantId.toLowerCase(java.util.Locale.ROOT);

        int inserted = jdbc.update("""
                INSERT INTO teams_inbound_activities(tenant_id,aad_object_id,activity_id)
                VALUES(?,?,?) ON CONFLICT DO NOTHING
                """, tenantId, aadObjectId, activityId);
        if (inserted == 0) {
            List<String> previousResponses = jdbc.query("""
                    SELECT response_text FROM teams_inbound_activities
                    WHERE tenant_id=? AND aad_object_id=? AND activity_id=?
                    """, (rs, row) -> rs.getString(1), tenantId, aadObjectId, activityId);
            return previousResponses.isEmpty() || previousResponses.getFirst().isBlank()
                    ? "I’m processing your message. Please try again in a moment."
                    : previousResponses.getFirst();
        }

        String text = activity.path("text").asText("").trim();
        if (channelContext) {
            text = text.replaceAll("(?is)<at[^>]*>.*?</at>", " ").replaceAll("\\s+", " ").trim();
        }
        String response;
        if (text.length() > 2000) {
            response = "Please keep a status update under 2,000 characters.";
        } else {
            Matcher linkCommand = LINK_COMMAND.matcher(text);
            if (linkCommand.matches()) {
                response = channelContext
                        ? "For account security, connect your account in a personal chat: sign into the dashboard, choose “Connect Teams”, then send /link and your one-time code to me in a personal chat."
                        : linkAccount(linkCommand.group(1), aadObjectId, tenantId, activity);
            } else {
                List<Long> users = jdbc.query("""
                        SELECT id FROM users WHERE teams_tenant_id=? AND teams_aad_object_id=?
                        """, (rs, row) -> rs.getLong(1), tenantId, aadObjectId);
                if (users.isEmpty()) {
                    response = channelContext
                            ? "This Teams account isn’t linked to a workspace account yet. Sign into the dashboard, choose “Connect Teams”, then send /link and your one-time code to me in a personal chat."
                            : "This Teams chat isn’t linked to a workspace account yet. Sign into the dashboard, choose “Connect Teams”, then send /link followed by your one-time code here.";
                } else if (text.isBlank()) {
                    response = processButtonReply(users.getFirst(), activity.path("value"));
                    if (response == null) response = "Please send a text update with the task ID, or type “what did you record”.";
                } else if (channelContext && HELP_COMMAND.matcher(text).matches()) {
                    response = processHelperRequest(users.getFirst(), text);
                } else {
                    response = processButtonReply(users.getFirst(), activity.path("value"));
                    if (response == null) response = agent.processVerifiedTeamsReply(users.getFirst(), text);
                }
            }
        }
        jdbc.update("""
                UPDATE teams_inbound_activities
                SET user_id=(SELECT id FROM users WHERE teams_tenant_id=? AND teams_aad_object_id=?),
                    response_text=?
                WHERE tenant_id=? AND aad_object_id=? AND activity_id=?
                """, tenantId, aadObjectId, response, tenantId, aadObjectId, activityId);
        return response;
    }

    private String processHelperRequest(long requesterId, String text) {
        Matcher command = HELP_COMMAND.matcher(text);
        if (!command.matches()) throw new IllegalStateException("Helper command did not match");
        String taskKey = command.group(1);
        String helper = command.group(2).trim();
        List<Long> taskIds = jdbc.query("""
                SELECT t.id FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                WHERE lower(t.task_key)=lower(?) AND ta.user_id=?
                """, (rs, row) -> rs.getLong(1), taskKey, requesterId);
        if (taskIds.isEmpty()) return "That task ID is not assigned to your workspace account.";
        try {
            Map<String, Object> result = agent.askBlockerOwner(requesterId, taskIds.getFirst(), helper);
            return "Asked " + result.get("owner") + " (" + result.get("email") + ") to help with " +
                    taskKey.toUpperCase(java.util.Locale.ROOT) + ". The request was posted in this shared channel.";
        } catch (IllegalArgumentException error) {
            return error.getMessage();
        }
    }

    private String processButtonReply(long userId, JsonNode value) {
        JsonNode taskId = value.path("taskId");
        String status = value.path("status").asText("");
        if (!value.isObject() || !taskId.isIntegralNumber() || taskId.asLong() < 1 || status.isBlank()) {
            return null;
        }
        return agent.processVerifiedTeamsButtonReply(userId, taskId.asLong(), status);
    }

    private String linkAccount(String code, String aadObjectId, String tenantId, JsonNode activity) {
        if (code == null || code.isBlank()) {
            return "To connect your account, send /link followed by the one-time code shown in your signed-in dashboard.";
        }
        String displayName = links.linkFromActivity(code, aadObjectId, tenantId, activity);
        if (displayName == null) {
            return "That code is invalid, expired, or belongs to a different Teams account. Generate a new code from the dashboard and try again.";
        }
        return "You’re connected as " + displayName + ". I’ll send your team check-ins here. Reply with a task ID and your status; type “what did you record” to review saved updates.";
    }

    private String required(JsonNode node, String field) {
        String value = node.path(field).asText("");
        if (value.isBlank()) throw new IllegalArgumentException("Teams activity is missing " + field);
        return value;
    }
}
