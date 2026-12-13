package com.pulse.statusagent.agent;

import com.pulse.statusagent.task.TaskService;
import com.pulse.statusagent.events.EventStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AgentService {
    private static final Logger log = LoggerFactory.getLogger(AgentService.class);
    private static final Pattern TASK_KEY = Pattern.compile("\\b([A-Z][A-Z0-9]+-\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private final JdbcTemplate jdbc;
    private final PingPolicy policy;
    private final TaskService tasks;
    private final ReplyParser parser;
    private final TeamsMessagingClient teams;
    private final EventStream events;
    @Value("${app.demo-mode:true}")
    private boolean demoMode;

    public AgentService(JdbcTemplate jdbc, PingPolicy policy, TaskService tasks, ReplyParser parser,
                        TeamsMessagingClient teams, EventStream events) {
        this.jdbc = jdbc; this.policy = policy; this.tasks = tasks; this.parser = parser; this.teams = teams; this.events = events;
    }

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public void scheduledCheck() {
        List<Map<String, Object>> due = jdbc.queryForList("""
                SELECT t.id,t.task_key,t.title,t.priority,t.status,t.progress_percent,t.tracker_status,
                       ta.user_id AS assignee_id,t.due_date,
                       u.display_name AS assignee,u.email AS assignee_email
                FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                JOIN users u ON u.id=ta.user_id
                WHERE t.status NOT IN ('COMPLETED') AND (t.priority='P1' OR t.due_date <= current_date + 1)
                """);
        Map<Long, List<Map<String, Object>>> grouped = due.stream().collect(
                java.util.stream.Collectors.groupingBy(row -> ((Number) row.get("assignee_id")).longValue()));
        for (var entry : grouped.entrySet()) {
            try {
                sendIfDue(entry.getKey(), entry.getValue());
            } catch (TeamsNotLinkedException error) {
                log.warn("Skipping Teams check-in for employee {}: {}", entry.getKey(), error.getMessage());
            } catch (TeamsChannelNotReadyException error) {
                log.warn("Skipping Teams channel check-in: {}", error.getMessage());
            }
        }
        escalateSilence();
    }

    @Transactional
    public Map<String, Object> sendNow(Long employeeId) {
        List<Map<String, Object>> pending = jdbc.queryForList("""
                SELECT t.id,t.task_key,t.title,t.priority,t.status,t.progress_percent,t.tracker_status,
                       ta.user_id AS assignee_id,t.due_date,
                       u.display_name AS assignee,u.email AS assignee_email
                FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                JOIN users u ON u.id=ta.user_id
                WHERE ta.user_id=? AND t.status <> 'COMPLETED' ORDER BY t.due_date NULLS LAST
                """, employeeId);
        if (pending.isEmpty()) throw new IllegalArgumentException("This employee has no pending tasks to ask about");
        send(employeeId, pending);
        return Map.of("sent", true, "taskCount", pending.size(), "employeeId", employeeId);
    }

    private void sendIfDue(long userId, List<Map<String, Object>> candidates) {
        List<Map<String, Object>> due = candidates.stream().filter(task -> {
            String priority = task.get("priority").toString();
            List<Map<String, Object>> latest = jdbc.queryForList(
                    "SELECT sent_at,replied_at FROM agent_pings WHERE task_id=? AND user_id=? ORDER BY sent_at DESC LIMIT 1",
                    task.get("id"), userId);
            if (latest.isEmpty()) return true;
            Map<String, Object> ping = latest.getFirst();
            Instant lastActivity = ping.get("replied_at") == null ? instant(ping.get("sent_at")) : instant(ping.get("replied_at"));
            return !Instant.now().isBefore(lastActivity.plus(policy.interval(priority, demoMode)));
        }).toList();
        if (!due.isEmpty()) send(userId, due);
    }

    private void send(long userId, List<Map<String, Object>> taskRows) {
        String taskList = taskRows.stream().map(task -> {
            String trackerStatus = task.get("tracker_status") == null ? "" :
                    ", tracker status: " + task.get("tracker_status");
            String progress = task.get("progress_percent") == null ? "not recorded" :
                    task.get("progress_percent") + "%";
            return "• " + task.get("task_key") + " — " + task.get("title") +
                    " (" + task.get("priority") + ", " + statusLabel(String.valueOf(task.get("status"))) +
                    trackerStatus + ", progress " + progress + ", target " + task.get("due_date") + ")";
        }).collect(java.util.stream.Collectors.joining("\n"));
        Map<String, Object> firstTask = taskRows.getFirst();
        String assignee = String.valueOf(firstTask.getOrDefault("assignee", "the assigned employee"));
        String email = String.valueOf(firstTask.getOrDefault("assignee_email", ""));
        String recipient = email.isBlank() ? assignee : assignee + " (" + email + ")";
        String instructions = teams.sharedChannelEnabled()
                ? "\n\nReply in this thread and @mention Teams Status-Chasing Agent with a task ID and status, " +
                    "for example “FBFM-122 in progress, 60% complete, ETA 2026-12-15”. " +
                    "If blocked and you need help, reply “HELP <task ID> <teammate email>” and @mention the bot."
                : "\n\nReply with your status, progress percentage, target date, comments, or blocker. " +
                    "You can also use the Done, In progress, Blocked, or Need more time buttons.";
        String message = "Hi! I’m collecting task updates for your lead.\nAssignee: " + recipient +
                "\n\n" + taskList + instructions;
        teams.sendConsolidatedPing(userId, taskRows, message);
    }

    @Transactional
    public Map<String, Object> simulatorReply(long userId, Long taskId, String text) {
        if (taskId == null) {
            taskId = resolveAssignedTask(userId, text);
        }
        Boolean assigned = jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM task_assignees WHERE task_id=? AND user_id=?)",
                Boolean.class, taskId, userId);
        if (!Boolean.TRUE.equals(assigned)) {
            throw new IllegalArgumentException("That task is not assigned to the selected employee");
        }
        return tasks.applyStatus(taskId, userId, text, "TEAMS", parser);
    }

    @Transactional
    public String processVerifiedTeamsReply(long userId, String text) {
        String reply = text == null ? "" : text.trim();
        if (reply.isEmpty()) return "Please send a task ID and your status update.";
        if (reply.matches("(?i)^/?what did you record\\??$")) {
            List<Map<String, Object>> updates = jdbc.queryForList("""
                    SELECT t.task_key,s.status,s.summary,s.blocker,s.new_eta,s.progress_percent
                    FROM status_updates s JOIN tasks t ON t.id=s.task_id
                    WHERE s.user_id=? ORDER BY s.created_at DESC LIMIT 5
                    """, userId);
            if (updates.isEmpty()) return "I haven’t recorded any status updates for you yet.";
            String lines = updates.stream().map(update -> {
                String line = update.get("task_key") + ": " + statusLabel(update.get("status").toString());
                if (update.get("blocker") != null) line += " — blocker: " + update.get("blocker");
                if (update.get("new_eta") != null) line += " — ETA: " + update.get("new_eta");
                if (update.get("progress_percent") != null) line += " — progress: " + update.get("progress_percent") + "%";
                return line;
            }).collect(java.util.stream.Collectors.joining("\n"));
            return "Here’s what I recorded for you:\n" + lines;
        }
        if (reply.matches("(?i)^/?summary$")) {
            String role = jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, userId);
            if ("EMPLOYEE".equals(role)) return "The team summary is available to managers and admins.";
            Map<String, Object> counts = jdbc.queryForMap("""
                    SELECT count(*) FILTER (WHERE status<>'COMPLETED') AS open,
                           count(*) FILTER (WHERE status='BLOCKED') AS blocked,
                           count(*) FILTER (WHERE status<>'COMPLETED' AND due_date<current_date) AS overdue
                    FROM tasks
                    """);
            List<Map<String, Object>> blocked = jdbc.queryForList("""
                    SELECT task_key,title FROM tasks WHERE status='BLOCKED'
                    ORDER BY due_date NULLS LAST LIMIT 5
                    """);
            String blockedList = blocked.isEmpty() ? "None" : blocked.stream()
                    .map(task -> task.get("task_key") + " — " + task.get("title"))
                    .collect(java.util.stream.Collectors.joining("\n"));
            return "Team status: " + counts.get("open") + " open, " + counts.get("blocked") +
                    " blocked, " + counts.get("overdue") + " overdue.\nBlocked tasks:\n" + blockedList;
        }

        try {
            Map<String, Object> result = simulatorReply(userId, null, reply);
            Object recorded = result.get("recorded");
            if (!(recorded instanceof Map<?, ?> fields)) {
                throw new IllegalStateException("Status parser returned an invalid result");
            }
            Object task = result.get("task");
            if (!(task instanceof Map<?, ?> taskFields)) {
                throw new IllegalStateException("Status update did not return its task");
            }
            String taskKey = String.valueOf(taskFields.get("task_key"));
            String recordedMessage = "Recorded " + statusLabel(String.valueOf(fields.get("status"))) +
                    " for " + taskKey + ": " + fields.get("summary");
            if (fields.get("progressPercent") instanceof Number progress) {
                recordedMessage += " Progress: " + progress + "%.";
            }
            if (fields.get("eta") instanceof String eta && !eta.isBlank()) {
                recordedMessage += " ETA: " + eta + ".";
            }
            if ("BLOCKED".equals(String.valueOf(fields.get("status")))) {
                recordedMessage += teams.sharedChannelEnabled()
                        ? "\nTo ask a teammate to help, reply and @mention the bot: HELP " +
                            taskKey + " teammate@company.com."
                        : "\nTo ask a teammate to help, reply: HELP " + taskKey + " teammate@company.com.";
            }
            return recordedMessage;
        } catch (IllegalArgumentException error) {
            return error.getMessage();
        }
    }

    @Transactional
    public String processVerifiedTeamsButtonReply(long userId, long taskId, String status) {
        String reply = switch (status) {
            case "COMPLETED" -> "Done";
            case "IN_PROGRESS" -> "In progress";
            case "BLOCKED" -> "Blocked";
            case "ON_HOLD" -> "Need more time";
            default -> null;
        };
        if (reply == null) return "That status button is not supported. Reply with your update and task ID.";
        List<String> taskKeys = jdbc.query("""
                SELECT t.task_key FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                WHERE t.id=? AND ta.user_id=?
                """, (rs, row) -> rs.getString(1), taskId, userId);
        if (taskKeys.isEmpty()) return "That task isn’t assigned to your workspace account.";

        Map<String, Object> result = tasks.applyStatus(taskId, userId, reply, "TEAMS", parser);
        Object recorded = result.get("recorded");
        if (!(recorded instanceof Map<?, ?> fields)) {
            throw new IllegalStateException("Status parser returned an invalid result");
        }
        return "Recorded " + statusLabel(String.valueOf(fields.get("status"))) +
                " for " + taskKeys.getFirst() + ".";
    }

    @Transactional
    public Map<String, Object> askBlockerOwner(long requesterId, long taskId, String ownerName) {
        if (ownerName == null || ownerName.isBlank()) throw new IllegalArgumentException("Enter the blocker owner's name or email");
        Map<String, Object> task = jdbc.queryForMap("SELECT id,title,task_key,status FROM tasks WHERE id=?", taskId);
        Boolean assigned = jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM task_assignees WHERE task_id=? AND user_id=?)",
                Boolean.class, taskId, requesterId);
        if (!Boolean.TRUE.equals(assigned)) {
            throw new IllegalArgumentException("The selected task is not assigned to this team member");
        }
        if (!"BLOCKED".equals(task.get("status"))) {
            throw new IllegalArgumentException("Mark this task as blocked before requesting helper support");
        }
        List<Map<String, Object>> matches = jdbc.queryForList("""
                SELECT id,display_name,email FROM users WHERE role='EMPLOYEE'
                  AND (lower(email)=lower(?) OR lower(display_name)=lower(?))
                """, ownerName.trim(), ownerName.trim());
        if (matches.size() != 1) throw new IllegalArgumentException("That blocker owner does not match one unique workspace employee");
        Map<String, Object> helper = matches.getFirst();
        Long ownerId = ((Number) helper.get("id")).longValue();
        String helperEmail = String.valueOf(helper.get("email"));
        String helperName = String.valueOf(helper.get("display_name"));
        jdbc.update("UPDATE tasks SET blocker_owner=?,last_updated=now() WHERE id=?", helperEmail, taskId);
        jdbc.update("""
                INSERT INTO task_assignees(task_id,user_id,assigned_by_id)
                VALUES(?,?,?) ON CONFLICT (task_id,user_id) DO NOTHING
                """, taskId, ownerId, requesterId);
        String request = "Could you help unblock " + task.get("task_key") + " — " + task.get("title") + "? " +
                "A teammate reported that they are waiting on you.";
        jdbc.update("INSERT INTO notifications(user_id,task_id,message) VALUES(?,?,?)", ownerId, taskId, request);
        Long leadId = jdbc.queryForObject("SELECT id FROM users WHERE role IN ('MANAGER','ADMIN') ORDER BY CASE role WHEN 'MANAGER' THEN 0 ELSE 1 END LIMIT 1", Long.class);
        jdbc.update("INSERT INTO notifications(user_id,task_id,message) VALUES(?,?,?)",
                leadId, taskId, "A blocker follow-up was requested from " + helperName + " for " + task.get("task_key") + ".");
        jdbc.update("INSERT INTO task_history(task_id,actor_id,action,details) VALUES(?,?,?,?)",
                taskId, requesterId, "BLOCKER_FOLLOW_UP", "Assigned " + helperName + " to help with the blocker");
        teams.sendBlockerHelpNotification(taskId, requesterId, ownerId);
        events.publish("blocker-follow-up");
        return Map.of("sent", true, "owner", helperName, "email", helperEmail);
    }

    public List<Map<String, Object>> inbox(long userId) {
        return jdbc.queryForList("""
                SELECT p.id,p.task_id,p.message,p.sent_at,p.replied_at,t.task_key,t.title,t.status,t.priority
                FROM agent_pings p JOIN tasks t ON t.id=p.task_id WHERE p.user_id=?
                ORDER BY p.sent_at DESC LIMIT 40
                """, userId);
    }

    public Map<String, Object> recorded(long userId) {
        return Map.of("updates", jdbc.queryForList("""
                SELECT t.task_key,t.title,s.status,s.raw_reply,s.blocker,s.new_eta,s.created_at
                FROM status_updates s JOIN tasks t ON t.id=s.task_id WHERE s.user_id=? ORDER BY s.created_at DESC LIMIT 30
                """, userId),
                "tasks", jdbc.queryForList("""
                        SELECT t.task_key,t.title,t.status,t.priority,t.due_date,t.blocker,t.progress_percent
                        FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                        WHERE ta.user_id=? ORDER BY t.due_date
                        """, userId));
    }

    private void escalateSilence() {
        List<Map<String, Object>> silent = jdbc.queryForList("""
                SELECT min(p.id) AS ping_id,p.task_id,p.user_id,min(p.sent_at) AS sent_at,
                       t.priority,u.display_name AS assignee
                FROM agent_pings p JOIN tasks t ON t.id=p.task_id JOIN users u ON u.id=p.user_id
                WHERE p.replied_at IS NULL AND p.escalated_at IS NULL AND t.status<>'COMPLETED'
                  AND NOT EXISTS (SELECT 1 FROM escalation_events e
                                  WHERE e.task_id=p.task_id AND e.assignee_id=p.user_id AND e.resolved=false)
                GROUP BY p.task_id,p.user_id,t.priority,u.display_name
                """);
        for (Map<String, Object> row : silent) {
            String priority = row.get("priority").toString();
            Instant sentAt = instant(row.get("sent_at"));
            if (policy.shouldEscalate(priority, sentAt, Instant.now(), demoMode)) {
                Long lead = jdbc.queryForObject("SELECT id FROM users WHERE role IN ('MANAGER','ADMIN') ORDER BY CASE role WHEN 'MANAGER' THEN 0 ELSE 1 END LIMIT 1", Long.class);
                jdbc.update("INSERT INTO escalation_events(task_id,assignee_id,lead_id,reason) VALUES(?,?,?,?)",
                        row.get("task_id"), row.get("user_id"), lead, "No response to status check");
                jdbc.update("INSERT INTO notifications(user_id,task_id,message) VALUES(?,?,?)", lead, row.get("task_id"),
                        "No response from " + row.get("assignee") + " to a " + priority + " status check.");
                jdbc.update("UPDATE agent_pings SET escalated_at=now() WHERE task_id=? AND user_id=? AND replied_at IS NULL",
                        row.get("task_id"), row.get("user_id"));
                events.publish("escalation");
            }
        }
    }

    private Instant instant(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof java.time.OffsetDateTime dateTime) return dateTime.toInstant();
        if (value instanceof Instant instant) return instant;
        throw new IllegalStateException("Unsupported database timestamp type: " + value.getClass().getName());
    }

    private Long resolveAssignedTask(long userId, String text) {
        List<Map<String, Object>> assigned = jdbc.queryForList("""
                SELECT t.id,t.task_key FROM tasks t
                JOIN task_assignees ta ON ta.task_id=t.id
                WHERE ta.user_id=?
                """, userId);
        List<Map<String, Object>> matches = assigned.stream()
                .filter(task -> containsTaskKey(text, String.valueOf(task.get("task_key"))))
                .toList();
        if (matches.size() > 1) {
            throw new IllegalArgumentException("I found more than one matching task ID. Please include the exact tracker number.");
        }
        if (matches.size() == 1) return ((Number) matches.getFirst().get("id")).longValue();
        if (TASK_KEY.matcher(text).find()) {
            throw new IllegalArgumentException("That task ID is not assigned to your workspace account.");
        }
        if (assigned.isEmpty()) {
            throw new IllegalArgumentException("I couldn’t find any tasks assigned to your workspace account.");
        }
        throw new IllegalArgumentException("Please include the exact tracker number from your task list with your update.");
    }

    private boolean containsTaskKey(String text, String taskKey) {
        String normalizedText = text == null ? "" : text.replaceAll("\\s+", " ");
        String normalizedKey = taskKey.trim().replaceAll("\\s+", " ");
        String quotedKey = Pattern.quote(normalizedKey).replace(" ", "\\E\\s+\\Q");
        return Pattern.compile("(?i)(?<![A-Za-z0-9])" + quotedKey + "(?![A-Za-z0-9])")
                .matcher(normalizedText).find();
    }

    private String statusLabel(String status) {
        return switch (status) {
            case "NOT_STARTED" -> "Not started";
            case "IN_PROGRESS" -> "In progress";
            case "ON_HOLD" -> "On hold";
            case "BLOCKED" -> "Blocked";
            case "COMPLETED" -> "Completed";
            default -> status;
        };
    }
}
