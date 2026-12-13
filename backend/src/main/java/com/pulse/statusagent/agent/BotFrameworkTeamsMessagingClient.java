package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pulse.statusagent.events.EventStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "app.teams", name = "transport", havingValue = "botframework")
public class BotFrameworkTeamsMessagingClient implements TeamsMessagingClient {
    private static final Logger log = LoggerFactory.getLogger(BotFrameworkTeamsMessagingClient.class);
    private static final String CONNECTOR_SCOPE = "https://api.botframework.com/.default";

    private final JdbcTemplate jdbc;
    private final EventStream events;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String botId;
    private final String botSecret;
    private final String tenantId;
    private final String authTenant;
    private final String channelTeamId;
    private final String channelId;
    private CachedToken cachedToken;

    public BotFrameworkTeamsMessagingClient(
            JdbcTemplate jdbc,
            EventStream events,
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${app.teams.bot-id:}") String botId,
            @Value("${app.teams.bot-secret:}") String botSecret,
            @Value("${app.teams.tenant-id:}") String tenantId,
            @Value("${app.teams.bot-auth-tenant:}") String authTenant,
            @Value("${app.teams.channel-team-id:}") String channelTeamId,
            @Value("${app.teams.channel-id:}") String channelId) {
        this.jdbc = jdbc;
        this.events = events;
        this.restClient = restClientBuilder.build();
        this.objectMapper = objectMapper;
        this.botId = requireConfigured(botId, "TEAMS_BOT_ID");
        this.botSecret = requireConfigured(botSecret, "TEAMS_BOT_SECRET");
        this.tenantId = requireConfigured(tenantId, "MICROSOFT_TENANT_ID");
        this.authTenant = authTenant == null || authTenant.isBlank() ? this.tenantId : authTenant.trim();
        this.channelTeamId = channelTeamId == null ? "" : channelTeamId.trim();
        this.channelId = channelId == null ? "" : channelId.trim();
        if (this.channelTeamId.isBlank() != this.channelId.isBlank()) {
            throw new IllegalStateException("TEAMS_CHANNEL_TEAM_ID and TEAMS_CHANNEL_ID must be configured together");
        }
        if (!this.authTenant.matches("[A-Za-z0-9.-]+")) {
            throw new IllegalStateException("TEAMS_BOT_AUTH_TENANT must be a tenant ID or botframework.com");
        }
    }

    @Override
    public void sendConsolidatedPing(long userId, List<Map<String, Object>> tasks, String message) {
        if (tasks == null || tasks.isEmpty()) {
            throw new IllegalArgumentException("Cannot send a Teams check-in without tasks");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Cannot send an empty Teams check-in");
        }

        if (sharedChannelEnabled()) {
            Map<String, Object> firstTask = tasks.getFirst();
            String assignee = String.valueOf(firstTask.getOrDefault("assignee", "the assigned employee"));
            String email = String.valueOf(firstTask.getOrDefault("assignee_email", ""));
            String recipient = email.isBlank() ? assignee : assignee + " (" + email + ")";
            sendChannelText(loadChannelConversationReference(),
                    "Status check-in for " + recipient + "\n\n" + message);
        } else {
            JsonNode reference = loadConversationReference(userId);
            sendText(reference, message, tasks);
        }

        for (Map<String, Object> task : tasks) {
            jdbc.update("INSERT INTO agent_pings(user_id,task_id,message) VALUES(?,?,?)",
                    userId, task.get("id"), message);
        }
        jdbc.update("INSERT INTO notifications(user_id,message,channel) VALUES(?,?,'TEAMS')", userId, message);
        events.publish("ping");
    }

    @Override
    public void sendTaskAssignmentNotifications(List<Long> taskIds) {
        if (!sharedChannelEnabled() || taskIds == null || taskIds.isEmpty()) return;

        Map<Long, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Long taskId : taskIds) {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT t.id,t.task_key,t.title,t.priority,t.due_date,u.id AS assignee_id,
                           u.display_name AS assignee,u.email AS assignee_email
                    FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                    JOIN users u ON u.id=ta.user_id WHERE t.id=?
                    """, taskId);
            for (Map<String, Object> row : rows) {
                long assigneeId = ((Number) row.get("assignee_id")).longValue();
                grouped.computeIfAbsent(assigneeId, ignored -> new ArrayList<>()).add(row);
            }
        }

        JsonNode reference = loadChannelConversationReference();
        for (List<Map<String, Object>> assignedTasks : grouped.values()) {
            Map<String, Object> assignee = assignedTasks.getFirst();
            String assigneeName = String.valueOf(assignee.get("assignee"));
            String assigneeEmail = String.valueOf(assignee.get("assignee_email"));
            String taskLines = assignedTasks.stream()
                    .map(task -> "• " + task.get("task_key") + " — " + task.get("title") +
                            " (" + task.get("priority") + ", due " + task.get("due_date") + ")")
                    .collect(java.util.stream.Collectors.joining("\n"));
            String message = "Task assignment update\nAssignee: " + assigneeName + " (" + assigneeEmail + ")\n\n" +
                    taskLines + "\n\nPlease update this task in the dashboard or reply in this thread " +
                    "and @mention the bot with the task ID and your status.";
            sendChannelText(reference, message);
            for (Map<String, Object> task : assignedTasks) {
                jdbc.update("INSERT INTO notifications(user_id,task_id,channel,message) VALUES(?,?,'TEAMS',?)",
                        assignee.get("assignee_id"), task.get("id"), message);
            }
        }
        events.publish("task-assignment");
    }

    @Override
    public void sendBlockerHelpNotification(long taskId, long requesterId, long helperId) {
        if (!sharedChannelEnabled()) return;
        Map<String, Object> details = jdbc.queryForMap("""
                SELECT t.task_key,t.title,t.blocker,
                       requester.display_name AS requester_name,requester.email AS requester_email,
                       helper.display_name AS helper_name,helper.email AS helper_email
                FROM tasks t
                JOIN users requester ON requester.id=?
                JOIN users helper ON helper.id=?
                WHERE t.id=?
                """, requesterId, helperId, taskId);
        String blocker = details.get("blocker") == null ? "No blocker details were provided." :
                String.valueOf(details.get("blocker"));
        String message = "Blocker help requested\nTask: " + details.get("task_key") + " — " +
                details.get("title") + "\nAssignee: " + details.get("requester_name") + " (" +
                details.get("requester_email") + ")\nHelper: " + details.get("helper_name") + " (" +
                details.get("helper_email") + ")\nBlocker: " + blocker;
        sendChannelText(loadChannelConversationReference(), message);
        events.publish("blocker-help");
    }

    @Override
    public boolean sharedChannelEnabled() {
        return !channelTeamId.isBlank() && !channelId.isBlank();
    }

    public boolean captureChannelConversation(JsonNode activity) {
        if (!sharedChannelEnabled()) return false;
        JsonNode channelData = activity.path("channelData");
        String activityTeamId = firstText(channelData.path("team"), "id");
        String activityChannelId = firstText(channelData.path("channel"), "id");
        String activityTenantId = firstText(channelData.path("tenant"), "id");
        if (!channelTeamId.equalsIgnoreCase(activityTeamId)
                || !channelId.equalsIgnoreCase(activityChannelId)) {
            return false;
        }
        if (activityTenantId.isBlank()) {
            activityTenantId = activity.path("conversation").path("tenantId").asText("");
        }
        if (!tenantId.equalsIgnoreCase(activityTenantId)) {
            throw new IllegalArgumentException("Teams channel activity is from an unexpected tenant");
        }
        String serviceUrl = requiredActivityText(activity, "serviceUrl");
        TeamsServiceUrl.requireApproved(serviceUrl);
        requiredText(activity.path("conversation"), "id", -1);
        JsonNode bot = activity.path("recipient");
        if (!bot.isObject() || bot.path("id").asText("").isBlank()) {
            throw new IllegalArgumentException("Teams channel activity is missing the bot identity");
        }

        ObjectNode conversation = activity.path("conversation").deepCopy();
        if (!conversation.hasNonNull("tenantId")) conversation.put("tenantId", tenantId);
        ObjectNode reference = objectMapper.createObjectNode();
        reference.put("serviceUrl", serviceUrl);
        reference.put("channelId", activity.path("channelId").asText("msteams"));
        reference.put("teamId", channelTeamId);
        reference.put("teamsChannelId", channelId);
        reference.set("conversation", conversation);
        reference.set("bot", bot.deepCopy());

        try {
            jdbc.update("""
                    INSERT INTO teams_channel_conversations(tenant_id,team_id,channel_id,conversation_ref,updated_at)
                    VALUES(?,?,?,?,now())
                    ON CONFLICT (tenant_id,team_id,channel_id) DO UPDATE
                    SET conversation_ref=EXCLUDED.conversation_ref,updated_at=now()
                    """, tenantId, channelTeamId, channelId, objectMapper.writeValueAsString(reference));
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("Could not save Teams channel conversation reference", exception);
        }
        log.info("Registered Teams channel conversation for configured team/channel");
        return true;
    }

    public void replyToActivity(JsonNode incomingActivity, String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Cannot send an empty Teams reply");
        }
        ObjectNode reference = objectMapper.createObjectNode();
        reference.put("serviceUrl", requiredActivityText(incomingActivity, "serviceUrl"));
        reference.put("channelId", requiredActivityText(incomingActivity, "channelId"));
        reference.set("conversation", incomingActivity.path("conversation").deepCopy());
        reference.set("bot", incomingActivity.path("recipient").deepCopy());
        reference.set("user", incomingActivity.path("from").deepCopy());
        if (incomingActivity.hasNonNull("id")) reference.put("replyToId", incomingActivity.path("id").asText());
        sendText(reference, message, List.of());
    }

    private void sendChannelText(JsonNode reference, String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Cannot send an empty Teams channel message");
        }
        String serviceUrl = requiredText(reference, "serviceUrl", -1);
        String conversationId = requiredText(reference.path("conversation"), "id", -1);
        JsonNode bot = reference.path("bot");
        if (bot.isMissingNode() || bot.path("id").asText("").isBlank()) {
            throw new IllegalStateException("Teams channel conversation reference has no bot identity");
        }
        URI serviceUri = TeamsServiceUrl.requireApproved(serviceUrl);
        URI activityUri = UriComponentsBuilder.fromUri(serviceUri)
                .pathSegment("v3", "conversations", conversationId, "activities")
                .build()
                .encode()
                .toUri();
        ObjectNode activity = objectMapper.createObjectNode();
        activity.put("type", "message");
        activity.put("text", message);
        activity.put("channelId", reference.path("channelId").asText("msteams"));
        activity.put("serviceUrl", serviceUrl);
        activity.set("from", bot.deepCopy());
        activity.set("conversation", reference.path("conversation").deepCopy());

        restClient.post()
                .uri(activityUri)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth(accessToken()))
                .body(activity)
                .retrieve()
                .toBodilessEntity();
    }

    private JsonNode loadChannelConversationReference() {
        if (!sharedChannelEnabled()) {
            throw new IllegalStateException("Configure TEAMS_CHANNEL_TEAM_ID and TEAMS_CHANNEL_ID to enable channel notifications");
        }
        List<String> references = jdbc.query("""
                        SELECT conversation_ref FROM teams_channel_conversations
                        WHERE tenant_id=? AND team_id=? AND channel_id=?
                        """,
                (resultSet, rowNumber) -> resultSet.getString(1),
                tenantId, channelTeamId, channelId);
        if (references.isEmpty() || references.getFirst().isBlank()) {
            throw new TeamsChannelNotReadyException(
                    "The bot has not received an activity from the configured Teams channel. Add it to the channel and @mention it once.");
        }
        try {
            return objectMapper.readTree(references.getFirst());
        } catch (Exception exception) {
            throw new IllegalStateException("Stored Teams channel conversation reference is not valid JSON", exception);
        }
    }

    private String firstText(JsonNode node, String field) {
        return node.path(field).asText("");
    }

    private void sendText(JsonNode reference, String message, List<Map<String, Object>> tasks) {
        String serviceUrl = requiredText(reference, "serviceUrl", -1);
        String conversationId = requiredText(reference.path("conversation"), "id", -1);
        JsonNode bot = reference.path("bot");
        JsonNode recipient = reference.path("user");
        if (bot.isMissingNode() || bot.path("id").asText("").isBlank()) {
            throw new IllegalStateException("Teams conversation reference has no bot identity");
        }
        if (recipient.isMissingNode() || recipient.path("id").asText("").isBlank()) {
            throw new IllegalStateException("Teams conversation reference has no recipient");
        }

        URI serviceUri = TeamsServiceUrl.requireApproved(serviceUrl);
        URI activityUri = UriComponentsBuilder.fromUri(serviceUri)
                .pathSegment("v3", "conversations", conversationId, "activities")
                .build()
                .encode()
                .toUri();
        ObjectNode activity = objectMapper.createObjectNode();
        activity.put("type", "message");
        activity.put("text", message);
        activity.put("channelId", reference.path("channelId").asText("msteams"));
        activity.put("serviceUrl", serviceUrl);
        activity.set("from", bot.deepCopy());
        activity.set("recipient", recipient.deepCopy());
        activity.set("conversation", reference.path("conversation").deepCopy());
        if (reference.hasNonNull("replyToId")) activity.put("replyToId", reference.path("replyToId").asText());
        String referenceTenant = reference.path("conversation").path("tenantId").asText(tenantId);
        if (!referenceTenant.isBlank() && !activity.path("conversation").hasNonNull("tenantId")) {
            ((ObjectNode) activity.path("conversation")).put("tenantId", referenceTenant);
        }
        if (!tasks.isEmpty()) {
            ObjectNode attachment = objectMapper.createObjectNode();
            attachment.put("contentType", "application/vnd.microsoft.card.adaptive");
            attachment.set("content", adaptiveCard(message, tasks));
            activity.putArray("attachments").add(attachment);
        }

        restClient.post()
                .uri(activityUri)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth(accessToken()))
                .body(activity)
                .retrieve()
                .toBodilessEntity();
    }

    private ObjectNode adaptiveCard(String message, List<Map<String, Object>> tasks) {
        ObjectNode card = objectMapper.createObjectNode();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        var body = card.putArray("body");
        String introduction = message.split("\\n\\n", 2)[0];
        body.addObject().put("type", "TextBlock").put("text", introduction).put("wrap", true);

        for (Map<String, Object> task : tasks) {
            ObjectNode taskLabel = body.addObject();
            taskLabel.put("type", "TextBlock");
            taskLabel.put("text", task.get("task_key") + " — " + task.get("title") +
                    " (" + task.get("priority") + ", due " + task.get("due_date") + ")");
            taskLabel.put("wrap", true);
            taskLabel.put("weight", "Bolder");

            ObjectNode actionSet = body.addObject();
            actionSet.put("type", "ActionSet");
            var actions = actionSet.putArray("actions");
            addStatusAction(actions, task, "Done", "COMPLETED");
            addStatusAction(actions, task, "In progress", "IN_PROGRESS");
            addStatusAction(actions, task, "Blocked", "BLOCKED");
            addStatusAction(actions, task, "Need more time", "ON_HOLD");
        }

        body.addObject().put("type", "TextBlock")
                .put("text", "Or reply with a task ID and a note about progress, blockers, or ETA.")
                .put("wrap", true)
                .put("isSubtle", true);
        return card;
    }

    private void addStatusAction(com.fasterxml.jackson.databind.node.ArrayNode actions,
                                 Map<String, Object> task, String label, String status) {
        ObjectNode action = actions.addObject();
        action.put("type", "Action.Submit");
        action.put("title", label);
        action.put("associatedInputs", "none");
        ObjectNode data = objectMapper.createObjectNode();
        data.put("taskId", ((Number) task.get("id")).longValue());
        data.put("status", status);
        action.set("data", data);
    }

    private JsonNode loadConversationReference(long userId) {
        List<String> references = jdbc.query(
                "SELECT teams_conversation_ref FROM users WHERE id=?",
                (resultSet, rowNumber) -> resultSet.getString(1),
                userId);
        if (references.isEmpty() || references.getFirst() == null || references.getFirst().isBlank()) {
            throw new TeamsNotLinkedException(userId);
        }
        try {
            return objectMapper.readTree(references.getFirst());
        } catch (Exception exception) {
            throw new IllegalStateException("Stored Teams conversation reference for user " + userId +
                    " is not valid JSON", exception);
        }
    }

    private String accessToken() {
        synchronized (this) {
            Instant now = Instant.now();
            if (cachedToken != null && now.isBefore(cachedToken.expiresAt())) {
                return cachedToken.value();
            }

            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", botId);
            form.add("client_secret", botSecret);
            form.add("scope", CONNECTOR_SCOPE);
            TokenResponse response = restClient.post()
                    .uri("https://login.microsoftonline.com/" + authTenant + "/oauth2/v2.0/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);
            if (response == null || response.accessToken() == null || response.accessToken().isBlank()) {
                throw new IllegalStateException("Microsoft identity service returned no Bot Connector access token");
            }
            long cacheSeconds = Math.max(1, response.expiresIn() - 60);
            cachedToken = new CachedToken(response.accessToken(), now.plusSeconds(cacheSeconds));
            return cachedToken.value();
        }
    }

    private String requiredText(JsonNode node, String field, long userId) {
        String value = node.path(field).asText("");
        if (value.isBlank()) {
            throw new IllegalStateException("Teams conversation reference " +
                    (userId < 0 ? "" : "for user " + userId + " ") +
                    " is missing " + field);
        }
        return value;
    }

    private String requiredActivityText(JsonNode activity, String field) {
        String value = activity.path(field).asText("");
        if (value.isBlank()) throw new IllegalArgumentException("Teams activity is missing " + field);
        return value;
    }

    private String requireConfigured(String value, String variable) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(variable + " must be configured when TEAMS_TRANSPORT=botframework");
        }
        return value.trim();
    }

    private record TokenResponse(
            @com.fasterxml.jackson.annotation.JsonProperty("access_token") String accessToken,
            @com.fasterxml.jackson.annotation.JsonProperty("expires_in") long expiresIn) {}

    private record CachedToken(String value, Instant expiresAt) {}
}
