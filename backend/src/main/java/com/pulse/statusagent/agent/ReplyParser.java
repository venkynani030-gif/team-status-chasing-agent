package com.pulse.statusagent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.LocalDate;
import java.time.DayOfWeek;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ReplyParser {
    private static final Logger log = LoggerFactory.getLogger(ReplyParser.class);
    private static final Pattern ETA = Pattern.compile("\\b(\\d{4}-\\d{2}-\\d{2})\\b");
    private static final Pattern PROGRESS = Pattern.compile("(?i)(?<![\\d.])(100|[1-9]?\\d)(?![\\d.])\\s*(?:%|percent)");
    private static final Pattern NEXT_WEEKDAY = Pattern.compile(
            "(?i)\\bnext\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b");
    private final String apiKey;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public ReplyParser(@Value("${app.llm-api-key:}") String apiKey, RestClient.Builder builder, ObjectMapper objectMapper) {
        this.apiKey = apiKey;
        this.restClient = builder.baseUrl("https://api.anthropic.com/v1").build();
        this.objectMapper = objectMapper;
    }

    public ParsedReply parse(String rawReply) {
        String text = rawReply == null ? "" : rawReply.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("Reply cannot be empty");
        if (!apiKey.isBlank()) {
            try {
                ParsedReply parsed = parseWithClaude(text);
                if (parsed != null) return parsed;
            } catch (RestClientException | JsonProcessingException | DateTimeParseException error) {
                log.warn("Claude reply parsing failed; using rules fallback: {}", error.getMessage());
            }
        }
        return parseWithRules(text);
    }

    private ParsedReply parseWithClaude(String text) throws JsonProcessingException {
        JsonNode response = restClient.post().uri("/messages")
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .body(Map.of("model", "claude-3-5-haiku-latest", "max_tokens", 250,
                        "system", "Parse a task status reply. Return only JSON with status (NOT_STARTED, IN_PROGRESS, ON_HOLD, BLOCKED, COMPLETED, or null), progress_percent (integer 0-100 or null), blocker, blocker_owner, new_eta (YYYY-MM-DD or null), confidence (0-1), summary. Never invent missing fields. Do not mark a task complete when a reported progress percentage is below 100.",
                        "messages", new Object[]{Map.of("role", "user", "content", text)}))
                .retrieve().body(JsonNode.class);
        JsonNode content = response == null ? null : response.path("content").path(0).path("text");
        if (content == null || content.isMissingNode()) return null;
        JsonNode result = objectMapper.readTree(content.asText());
        String statusText = result.path("status").asText("").trim();
        String status = statusText.isBlank() || "null".equalsIgnoreCase(statusText)
                ? null : statusText.toUpperCase(Locale.ROOT);
        if (status != null && !ListOfStatuses.contains(status)) return null;
        Integer progress = null;
        JsonNode progressNode = result.path("progress_percent");
        if (!progressNode.isMissingNode() && !progressNode.isNull() && !progressNode.asText().isBlank()) {
            try {
                progress = Integer.valueOf(progressNode.asText());
                if (progress < 0 || progress > 100) return null;
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        String etaText = result.path("new_eta").isNull() ? null : result.path("new_eta").asText(null);
        LocalDate eta = etaText == null || etaText.isBlank() ? null : LocalDate.parse(etaText);
        String blocker = result.path("blocker").isNull() ? null : result.path("blocker").asText(null);
        String owner = result.path("blocker_owner").isNull() ? null : result.path("blocker_owner").asText(null);
        double confidence = result.path("confidence").asDouble(0.5);
        confidence = Math.max(0, Math.min(1, confidence));
        String summary = result.path("summary").asText(text);
        return new ParsedReply(status, progress, blocker, owner, eta, confidence, summary);
    }

    private ParsedReply parseWithRules(String text) {
        String value = text.toLowerCase(Locale.ROOT);
        Matcher progressMatcher = PROGRESS.matcher(text);
        Integer progress = progressMatcher.find() ? Integer.valueOf(progressMatcher.group(1)) : null;
        String status = null;
        if (containsAny(value, "not started", "haven't started", "have not started")) {
            status = "NOT_STARTED";
        } else if (!containsAny(value, "not blocked", "no longer blocked", "not stuck", "no longer stuck") &&
                containsAny(value, "blocked", "can't", "cannot", "waiting on", "waiting for", "stuck")) {
            status = "BLOCKED";
        } else if (containsAny(value, "need more time", "more time")) {
            status = "ON_HOLD";
        } else if (containsAny(value, "hold", "paused")) {
            status = "ON_HOLD";
        } else if (progress != null) {
            status = progress == 100 ? "COMPLETED" : progress == 0 ? "NOT_STARTED" : "IN_PROGRESS";
        } else if (containsAny(value, "move to uat", "moved to uat", "in uat", "uat",
                "with dev", "in development", "in progress", "working", "in flight")) {
            status = "IN_PROGRESS";
        } else if (containsAny(value, "done", "completed", "finished", "shipped", "closed")) {
            status = "COMPLETED";
        } else if (containsAny(value, "started")) {
            status = "IN_PROGRESS";
        } else {
            status = null;
        }
        LocalDate eta = parseEta(text);
        String blocker = "BLOCKED".equals(status) ? text : null;
        String summary = text.length() > 160 ? text.substring(0, 157) + "..." : text;
        double confidence = status == null && progress == null && eta == null ? 0.4 : 0.72;
        return new ParsedReply(status, progress, blocker, null, eta, confidence, summary);
    }

    private LocalDate parseEta(String text) {
        Matcher etaMatcher = ETA.matcher(text);
        if (etaMatcher.find()) return LocalDate.parse(etaMatcher.group(1));
        String normalized = text.toLowerCase(Locale.ROOT);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (normalized.matches("(?s).*\\btomorrow\\b.*")) return today.plusDays(1);
        if (normalized.matches("(?s).*\\btoday\\b.*")) return today;
        Matcher weekday = NEXT_WEEKDAY.matcher(text);
        if (weekday.find()) {
            DayOfWeek day = switch (weekday.group(1).toLowerCase(Locale.ROOT)) {
                case "monday" -> DayOfWeek.MONDAY;
                case "tuesday" -> DayOfWeek.TUESDAY;
                case "wednesday" -> DayOfWeek.WEDNESDAY;
                case "thursday" -> DayOfWeek.THURSDAY;
                case "friday" -> DayOfWeek.FRIDAY;
                case "saturday" -> DayOfWeek.SATURDAY;
                default -> DayOfWeek.SUNDAY;
            };
            return today.with(TemporalAdjusters.next(day));
        }
        return null;
    }

    private boolean containsAny(String text, String... words) {
        for (String word : words) if (text.contains(word)) return true;
        return false;
    }

    public record ParsedReply(String status, Integer progressPercent, String blocker, String blockerOwner, LocalDate eta,
                             double confidence, String summary) {}

    private static final java.util.Set<String> ListOfStatuses = java.util.Set.of(
            "NOT_STARTED", "IN_PROGRESS", "ON_HOLD", "BLOCKED", "COMPLETED");
}
