package com.pulse.statusagent.task;

import com.pulse.statusagent.agent.ReplyParser;
import com.pulse.statusagent.agent.TeamsMessagingClient;
import com.pulse.statusagent.events.EventStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class TaskService {
    private final JdbcTemplate jdbc;
    private final EventStream events;
    private final TeamsMessagingClient teams;

    public TaskService(JdbcTemplate jdbc, EventStream events, TeamsMessagingClient teams) {
        this.jdbc = jdbc;
        this.events = events;
        this.teams = teams;
    }

    public List<Map<String, Object>> tasks(Long viewerId, String role, String query, String status, String priority) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id, t.task_key, t.title, t.description, t.department, t.priority, t.status,
                       t.start_date, t.due_date, t.delivery_date, t.progress_percent, t.tracker_status,
                       t.tracker_comments, t.reminder_at, t.notes, t.blocker, t.blocker_owner, t.eta,
                       t.last_updated, u.id AS assignee_id, u.display_name AS assignee, u.email AS assignee_email,
                       COALESCE((SELECT string_agg(ta.user_id::text, ',' ORDER BY ta.user_id)
                                 FROM task_assignees ta WHERE ta.task_id=t.id), '') AS assignee_ids,
                       COALESCE((SELECT string_agg(assigned.display_name, ', ' ORDER BY assigned.display_name)
                                 FROM task_assignees ta JOIN users assigned ON assigned.id=ta.user_id
                                 WHERE ta.task_id=t.id), '') AS assignees
                FROM tasks t LEFT JOIN users u ON u.id=t.assignee_id WHERE 1=1
                """);
        var args = new java.util.ArrayList<Object>();
        if ("EMPLOYEE".equals(role)) {
            sql.append(" AND EXISTS (SELECT 1 FROM task_assignees ta WHERE ta.task_id=t.id AND ta.user_id=?)");
            args.add(viewerId);
        }
        if (query != null && !query.isBlank()) {
            sql.append(" AND (lower(t.title) LIKE ? OR lower(t.task_key) LIKE ? OR EXISTS (" +
                    "SELECT 1 FROM task_assignees ta JOIN users assigned ON assigned.id=ta.user_id " +
                    "WHERE ta.task_id=t.id AND lower(assigned.display_name) LIKE ?))");
            String pattern = "%" + query.toLowerCase() + "%";
            args.add(pattern); args.add(pattern); args.add(pattern);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND t.status=?"); args.add(status);
        }
        if (priority != null && !priority.isBlank()) {
            sql.append(" AND t.priority=?"); args.add(priority);
        }
        sql.append(" ORDER BY CASE WHEN t.status='COMPLETED' THEN 1 ELSE 0 END, t.due_date NULLS LAST, t.priority");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    @Transactional
    public Map<String, Object> create(Map<String, Object> input, long actorId) {
        String key = required(input, "taskKey");
        String title = required(input, "title");
        validatePriority(value(input, "priority", "P3"));
        validateStatus(value(input, "status", "NOT_STARTED"));
        List<Long> assigneeIds = assigneeIds(input, null);
        validateAssigneeIds(assigneeIds);
        Long assigneeId = assigneeIds.isEmpty() ? null : assigneeIds.getFirst();
        if (!jdbc.queryForList("SELECT id FROM tasks WHERE lower(task_key)=lower(?)", key).isEmpty()) {
            throw new IllegalArgumentException("Task ID already exists; edit the existing task instead");
        }
        jdbc.update("""
                INSERT INTO tasks(task_key,title,description,assignee_id,assigned_by_id,department,priority,status,start_date,due_date,reminder_at,notes)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """, key, title, input.get("description"), assigneeId, actorId,
                value(input, "department", "Product"), value(input, "priority", "P3"),
                value(input, "status", "NOT_STARTED"), date(input.get("startDate")), date(input.get("dueDate")),
                timestamp(input.get("reminderAt")), input.get("notes"));
        Long taskId = jdbc.queryForObject("SELECT id FROM tasks WHERE task_key=?", Long.class, key);
        syncAssignees(taskId, assigneeIds, actorId);
        history(taskId, actorId, "CREATED", "Task created");
        notifyAssignees(assigneeIds, taskId, "You have been assigned: " + title);
        if (!assigneeIds.isEmpty()) teams.sendTaskAssignmentNotifications(List.of(taskId));
        events.publish("task");
        return jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", taskId);
    }

    @Transactional
    public Map<String, Object> update(long id, Map<String, Object> input, long actorId) {
        Map<String, Object> before = jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", id);
        if (input.containsKey("priority") && input.get("priority") != null) validatePriority(input.get("priority").toString());
        if (input.containsKey("status") && input.get("status") != null) validateStatus(input.get("status").toString());
        String newDue = input.containsKey("dueDate") ? (String) input.get("dueDate") : null;
        List<Long> previousAssignees = assignedUsers(id);
        boolean assignmentsProvided = input.containsKey("assigneeIds") || input.containsKey("assigneeId");
        List<Long> assignees = assignmentsProvided ? assigneeIds(input, null) : previousAssignees;
        if (assignmentsProvided) validateAssigneeIds(assignees);
        boolean assignmentsChanged = assignmentsProvided &&
                !Set.copyOf(previousAssignees).equals(Set.copyOf(assignees));
        Long assignee = assignmentsChanged
                ? (assignees.isEmpty() ? null : assignees.getFirst())
                : (before.get("assignee_id") == null ? null : ((Number) before.get("assignee_id")).longValue());
        Integer progress = input.containsKey("progressPercent") ? progressPercent(input.get("progressPercent")) : null;
        jdbc.update("""
                UPDATE tasks SET title=coalesce(?,title), description=coalesce(?,description),
                  assignee_id=?, department=coalesce(?,department), priority=coalesce(?,priority),
                  status=coalesce(?,status), due_date=coalesce(?,due_date),
                  delivery_date=coalesce(?,delivery_date), progress_percent=coalesce(?,progress_percent),
                  notes=coalesce(?,notes),
                  last_updated=now() WHERE id=?
                """, input.get("title"), input.get("description"), assignee, input.get("department"),
                input.get("priority"), input.get("status"), newDue == null ? null : date(newDue),
                date(input.get("deliveryDate")), progress, input.get("notes"), id);
        if (assignmentsChanged) {
            syncAssignees(id, assignees, actorId);
            notifyAssignees(assignees, id, "Task assignment updated: " + before.get("title"));
            history(id, actorId, "REASSIGNED", "Task reassigned");
            if (!assignees.isEmpty()) teams.sendTaskAssignmentNotifications(List.of(id));
        }
        if (newDue != null) {
            LocalDate previous = before.get("due_date") == null ? null : ((java.sql.Date) before.get("due_date")).toLocalDate();
            LocalDate current = LocalDate.parse(newDue);
            if (!current.equals(previous)) {
                jdbc.update("""
                        UPDATE reminders SET remind_at = remind_at + (? * interval '1 day')
                        WHERE task_id=? AND completed=false AND remind_at > now()
                        """, ReminderShift.days(previous, current), id);
                history(id, actorId, "DUE_DATE_CHANGED", "Due date changed to " + newDue + "; upcoming reminders shifted");
                        notifyAssignees(assignees, id, "The deadline for " + before.get("title") + " changed to " + newDue);
            }
        }
        history(id, actorId, "UPDATED", "Task details updated");
        events.publish("task");
        return jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", id);
    }

    @Transactional
    public Map<String, Object> applyStatus(long id, long userId, String rawReply, String source, ReplyParser parser) {
        Map<String, Object> task = jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", id);
        var parsed = parser.parse(rawReply);
        if (parsed.confidence() < 0.6 ||
                (parsed.status() == null && parsed.progressPercent() == null && parsed.eta() == null && parsed.blocker() == null)) {
            throw new IllegalArgumentException(
                    "I couldn’t confidently identify the task update. Please clarify the status and progress (0–100%).");
        }
        String recordedStatus = parsed.status() == null ? String.valueOf(task.get("status")) : parsed.status();
        jdbc.update("""
                UPDATE tasks SET status=COALESCE(?,status), blocker=COALESCE(?,blocker),
                  blocker_owner=COALESCE(?,blocker_owner), eta=COALESCE(?,eta),
                  progress_percent=COALESCE(?,progress_percent), last_updated=now() WHERE id=?
                """, parsed.status(), parsed.blocker(), parsed.blockerOwner(), parsed.eta(),
                parsed.progressPercent(), id);
        jdbc.update("""
                INSERT INTO status_updates(task_id,user_id,source,raw_reply,status,blocker,blocker_owner,new_eta,
                                           progress_percent,confidence,summary)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, id, userId, source, rawReply, recordedStatus, parsed.blocker(), parsed.blockerOwner(),
                parsed.eta(), parsed.progressPercent(), parsed.confidence(), parsed.summary());
        jdbc.update("INSERT INTO comments(task_id,author_id,body) VALUES(?,?,?)", id, userId, rawReply.trim());
        if ("COMPLETED".equals(recordedStatus)) {
            jdbc.update("UPDATE agent_pings SET replied_at=now() WHERE task_id=? AND replied_at IS NULL", id);
            jdbc.update("UPDATE escalation_events SET resolved=true WHERE task_id=? AND resolved=false", id);
        } else {
            jdbc.update("UPDATE agent_pings SET replied_at=now() WHERE task_id=? AND user_id=? AND replied_at IS NULL",
                    id, userId);
            jdbc.update("UPDATE escalation_events SET resolved=true WHERE task_id=? AND assignee_id=? AND resolved=false",
                    id, userId);
        }
        history(id, userId, "STATUS_UPDATED", "Status set to " + recordedStatus +
                (parsed.progressPercent() == null ? "" : "; progress " + parsed.progressPercent() + "%") + " via " + source);
        if ("COMPLETED".equals(recordedStatus)) {
            Long leadId = jdbc.queryForObject("SELECT id FROM users WHERE role IN ('MANAGER','ADMIN') ORDER BY CASE role WHEN 'MANAGER' THEN 0 ELSE 1 END LIMIT 1", Long.class);
            jdbc.update("INSERT INTO notifications(user_id,task_id,message) VALUES(?,?,?)",
                    leadId, id, "Task completed: " + task.get("task_key") + " — " + task.get("title"));
        }
        events.publish("status");
        return Map.of("task", jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", id),
                "recorded", Map.of("status", recordedStatus, "blocker", parsed.blocker() == null ? "" : parsed.blocker(),
                        "blockerOwner", parsed.blockerOwner() == null ? "" : parsed.blockerOwner(),
                        "eta", parsed.eta() == null ? "" : parsed.eta().toString(), "summary", parsed.summary(),
                        "progressPercent", parsed.progressPercent() == null ? "" : parsed.progressPercent(),
                        "confidence", parsed.confidence()));
    }

    public List<Map<String, Object>> comments(long taskId) {
        return jdbc.queryForList("""
                SELECT c.id,c.body,c.created_at,u.display_name AS author FROM comments c JOIN users u ON u.id=c.author_id
                WHERE c.task_id=? ORDER BY c.created_at DESC
                """, taskId);
    }

    public void addComment(long taskId, long authorId, String body) {
        if (body == null || body.isBlank()) throw new IllegalArgumentException("Comment cannot be empty");
        jdbc.update("INSERT INTO comments(task_id,author_id,body) VALUES(?,?,?)", taskId, authorId, body.trim());
        history(taskId, authorId, "COMMENTED", "Added a comment");
        events.publish("comment");
    }

    public List<Map<String, Object>> history(long taskId) {
        return jdbc.queryForList("""
                SELECT h.id,h.action,h.details,h.created_at,u.display_name AS actor FROM task_history h
                LEFT JOIN users u ON u.id=h.actor_id WHERE h.task_id=? ORDER BY h.created_at DESC
                """, taskId);
    }

    public Map<String, Object> summary(Long viewerId, String role) {
        String filter = "EMPLOYEE".equals(role)
                ? " WHERE EXISTS (SELECT 1 FROM task_assignees ta WHERE ta.task_id=tasks.id AND ta.user_id=" + viewerId + ")"
                : "";
        return jdbc.queryForMap("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE status='COMPLETED') AS completed,
                       count(*) FILTER (WHERE status='IN_PROGRESS') AS in_progress,
                       count(*) FILTER (WHERE status='BLOCKED') AS blocked,
                       count(*) FILTER (WHERE status NOT IN ('COMPLETED') AND due_date < current_date) AS overdue,
                       count(*) FILTER (WHERE status NOT IN ('COMPLETED') AND due_date = current_date) AS due_today
                FROM tasks
                """ + filter);
    }

    private void history(long taskId, Long actorId, String action, String details) {
        jdbc.update("INSERT INTO task_history(task_id,actor_id,action,details) VALUES(?,?,?,?)", taskId, actorId, action, details);
    }

    private void notifyAssignees(List<Long> userIds, long taskId, String message) {
        for (Long userId : userIds) {
            jdbc.update("INSERT INTO notifications(user_id,task_id,message) VALUES(?,?,?)", userId, taskId, message);
        }
    }

    private List<Long> assignedUsers(long taskId) {
        return jdbc.query("SELECT user_id FROM task_assignees WHERE task_id=? ORDER BY assigned_at,user_id",
                (rs, row) -> rs.getLong(1), taskId);
    }

    private List<Long> assigneeIds(Map<String, Object> input, Long fallback) {
        Object rawIds = input.get("assigneeIds");
        if (rawIds instanceof Collection<?> values) {
            LinkedHashSet<Long> unique = new LinkedHashSet<>();
            for (Object value : values) {
                Long id = number(value);
                if (id != null) unique.add(id);
            }
            return new ArrayList<>(unique);
        }
        if (input.containsKey("assigneeId")) {
            Long id = number(input.get("assigneeId"));
            return id == null ? List.of() : List.of(id);
        }
        return fallback == null ? List.of() : List.of(fallback);
    }

    private void validateAssigneeIds(List<Long> assigneeIds) {
        for (Long assigneeId : assigneeIds) {
            List<String> roles = jdbc.query("SELECT role FROM users WHERE id=?",
                    (rs, row) -> rs.getString(1), assigneeId);
            if (roles.size() != 1 || !"EMPLOYEE".equals(roles.getFirst())) {
                throw new IllegalArgumentException("Every assigned person must be an existing employee");
            }
        }
    }

    private void syncAssignees(long taskId, List<Long> assigneeIds, long actorId) {
        jdbc.update("DELETE FROM task_assignees WHERE task_id=?", taskId);
        for (Long assigneeId : assigneeIds) {
            jdbc.update("""
                    INSERT INTO task_assignees(task_id,user_id,assigned_by_id)
                    VALUES(?,?,?) ON CONFLICT (task_id,user_id) DO NOTHING
                    """, taskId, assigneeId, actorId);
        }
    }

    private String required(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (value == null || value.toString().isBlank()) throw new IllegalArgumentException(key + " is required");
        return value.toString().trim();
    }

    private String value(Map<String, Object> input, String key, String fallback) {
        Object value = input.get(key); return value == null ? fallback : value.toString();
    }

    private Long number(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        return Long.valueOf(value.toString());
    }

    private Integer progressPercent(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        try {
            int progress = Integer.parseInt(value.toString());
            if (progress < 0 || progress > 100) throw new NumberFormatException();
            return progress;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Progress must be a whole percentage from 0 to 100");
        }
    }

    private LocalDate date(Object value) {
        return value == null || value.toString().isBlank() ? null : LocalDate.parse(value.toString());
    }

    private java.time.OffsetDateTime timestamp(Object value) {
        return value == null || value.toString().isBlank() ? null : java.time.OffsetDateTime.parse(value.toString());
    }

    private void validatePriority(String value) {
        if (!List.of("P1", "P2", "P3", "P4").contains(value)) throw new IllegalArgumentException("Priority must be P1, P2, P3, or P4");
    }

    private void validateStatus(String value) {
        if (!List.of("NOT_STARTED", "IN_PROGRESS", "ON_HOLD", "BLOCKED", "COMPLETED").contains(value)) {
            throw new IllegalArgumentException("Status is not recognized");
        }
    }
}
