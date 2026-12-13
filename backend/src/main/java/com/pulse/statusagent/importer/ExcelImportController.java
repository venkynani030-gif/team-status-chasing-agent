package com.pulse.statusagent.importer;

import jakarta.servlet.http.HttpServletRequest;
import com.pulse.statusagent.agent.TeamsMessagingClient;
import com.pulse.statusagent.events.EventStream;
import com.pulse.statusagent.task.ReminderShift;
import org.apache.poi.ss.usermodel.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/import")
public class ExcelImportController {
    private static final List<String> FIELDS = List.of(
            "taskKey", "title", "description", "assignee", "priority", "status", "dueDate",
            "deliveryDate", "progress", "trackerComments", "department");
    private final JdbcTemplate jdbc;
    private final EventStream events;
    private final TeamsMessagingClient teams;
    private final Map<String, Preview> previews = new ConcurrentHashMap<>();

    public ExcelImportController(JdbcTemplate jdbc, EventStream events, TeamsMessagingClient teams) {
        this.jdbc = jdbc;
        this.events = events;
        this.teams = teams;
    }

    @PostMapping("/preview")
    public Map<String, Object> preview(@RequestParam("file") MultipartFile file, HttpServletRequest request) throws IOException {
        requireManager(request);
        if (file.isEmpty()) throw new IllegalArgumentException("Choose a non-empty .xlsx or .xls file");
        List<Map<String, String>> rows = new ArrayList<>();
        List<Map<String, String>> sourceRows = new ArrayList<>();
        Map<String, Integer> columnMap = new LinkedHashMap<>();
        Map<String, String> mapping = new LinkedHashMap<>();
        try (Workbook workbook = WorkbookFactory.create(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            if (sheet.getPhysicalNumberOfRows() < 2) throw new IllegalArgumentException("Workbook needs a header row and at least one task");
            Row header = sheet.getRow(sheet.getFirstRowNum());
            DataFormatter formatter = new DataFormatter();
            for (Cell cell : header) columnMap.put(formatter.formatCellValue(cell).trim(), cell.getColumnIndex());
            mapping = autoMap(columnMap);
            for (int i = sheet.getFirstRowNum() + 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;
                Map<String, String> source = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> column : columnMap.entrySet()) {
                    Cell cell = row.getCell(column.getValue());
                    String value = cell == null ? "" : formatter.formatCellValue(cell).trim();
                    if (cell != null && cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                        value = cell.getLocalDateTimeCellValue().toLocalDate().toString();
                    }
                    source.put(column.getKey(), value);
                }
                if (source.values().stream().anyMatch(value -> !value.isBlank())) {
                    sourceRows.add(source);
                    rows.add(mapRow(source, mapping));
                }
            }
            String id = UUID.randomUUID().toString();
            previews.put(id, new Preview(sourceRows, mapping));
            List<Map<String, Object>> shown = rows.stream().limit(20).map(this::validate).toList();
            return Map.of("previewId", id, "columns", new ArrayList<>(columnMap.keySet()),
                    "mapping", mapping, "rows", shown, "rowCount", rows.size());
        } catch (RuntimeException error) {
            throw error;
        } catch (IOException error) {
            throw new IllegalArgumentException("Could not read workbook: " + error.getMessage());
        }
    }

    @PostMapping("/preview/{previewId}")
    public Map<String, Object> revalidate(@PathVariable String previewId, @RequestBody Map<String, String> mapping,
                                          HttpServletRequest request) {
        requireManager(request);
        Preview preview = previews.get(previewId);
        if (preview == null) throw new IllegalArgumentException("Import preview expired; upload the workbook again");
        Set<String> columns = preview.sourceRows().isEmpty() ? Set.of() : preview.sourceRows().getFirst().keySet();
        for (String field : FIELDS) {
            String header = mapping.get(field);
            if (header != null && !header.isBlank() && !columns.contains(header)) {
                throw new IllegalArgumentException("Column mapping references an unknown header for " + field);
            }
        }
        List<Map<String, Object>> rows = preview.sourceRows().stream().map(row -> validate(mapRow(row, mapping))).limit(20).toList();
        return Map.of("rows", rows, "rowCount", preview.sourceRows().size());
    }

    @PostMapping("/commit/{previewId}")
    @Transactional
    public Map<String, Object> commit(@PathVariable String previewId, @RequestBody(required = false) Map<String, String> mappingOverride,
                                      HttpServletRequest request) {
        requireManager(request);
        Preview preview = previews.get(previewId);
        if (preview == null) throw new IllegalArgumentException("Import preview expired; upload the workbook again");
        Map<String, String> mapping = mappingOverride == null || mappingOverride.isEmpty() ? preview.mapping() : mappingOverride;
        List<String> errors = new ArrayList<>();
        List<Long> assignmentNotifications = new ArrayList<>();
        int upserted = 0;
        long actorId = (long) request.getAttribute("userId");
        List<IndexedRow> importRows = java.util.stream.IntStream.range(0, preview.sourceRows().size())
                .mapToObj(index -> new IndexedRow(index, mapRow(preview.sourceRows().get(index), mapping))).toList();
        List<IndexedRow> uniqueRows = TaskImportDeduplicator.keepLastByTaskId(importRows, item -> item.row().get("taskKey"));
        for (int i = 0; i < uniqueRows.size(); i++) {
            IndexedRow item = uniqueRows.get(i);
            Map<String, String> row = item.row();
            Map<String, Object> validation = validate(row);
            List<?> rowErrors = (List<?>) validation.get("errors");
            if (!rowErrors.isEmpty()) {
                errors.add("Row " + (item.index() + 2) + ": " +
                        rowErrors.stream().map(Object::toString).collect(java.util.stream.Collectors.joining(", ")));
                continue;
            }
            String key = row.get("taskKey");
            LocalDate dueDate = blank(row.get("dueDate")) ? null : LocalDate.parse(row.get("dueDate"));
            LocalDate deliveryDate = blank(row.get("deliveryDate")) ? null : LocalDate.parse(row.get("deliveryDate"));
            Integer progress = blank(row.get("progress")) ? null : parseProgress(row.get("progress"));
            List<Map<String, Object>> existing = jdbc.queryForList(
                    "SELECT id,due_date,assignee_id FROM tasks WHERE lower(task_key)=lower(?)", key);
            Long taskId = existing.isEmpty() ? null : ((Number) existing.getFirst().get("id")).longValue();
            Long previousAssignee = existing.isEmpty() || existing.getFirst().get("assignee_id") == null ? null :
                    ((Number) existing.getFirst().get("assignee_id")).longValue();
            List<Long> previousAssignees = taskId == null ? List.of() : taskAssignees(taskId);
            LocalDate oldDueDate = existing.isEmpty() || existing.getFirst().get("due_date") == null ? null :
                    ((java.sql.Date) existing.getFirst().get("due_date")).toLocalDate();
            List<Long> assigneeIds = blank(row.get("assignee"))
                    ? previousAssignees : resolveAssigneeIds(row.get("assignee"));
            Long assigneeId = blank(row.get("assignee")) ? previousAssignee :
                    (assigneeIds.isEmpty() ? null : assigneeIds.getFirst());
            String priority = blank(row.get("priority")) ? null : normalizedPriority(row.get("priority"));
            String status = normalizedStatus(row.get("status"));
            String trackerStatus = blank(row.get("status")) ? null : row.get("status").trim();
            jdbc.update("""
                    INSERT INTO tasks(task_key,title,description,assignee_id,assigned_by_id,department,priority,status,
                                      due_date,delivery_date,progress_percent,tracker_status,tracker_comments)
                    VALUES(?,?,?,?,?,COALESCE(?, 'Product'),COALESCE(?, 'P3'),?,?,?,?,?,?)
                    ON CONFLICT (lower(task_key)) DO UPDATE SET title=EXCLUDED.title,
                      description=COALESCE(EXCLUDED.description,tasks.description),
                      assignee_id=COALESCE(EXCLUDED.assignee_id,tasks.assignee_id),
                      department=CASE WHEN ? THEN tasks.department ELSE EXCLUDED.department END,
                      priority=CASE WHEN ? THEN tasks.priority ELSE EXCLUDED.priority END,
                      status=CASE WHEN ? THEN tasks.status ELSE EXCLUDED.status END,
                      due_date=COALESCE(EXCLUDED.due_date,tasks.due_date),
                      delivery_date=COALESCE(EXCLUDED.delivery_date,tasks.delivery_date),
                      progress_percent=COALESCE(EXCLUDED.progress_percent,tasks.progress_percent),
                      tracker_status=COALESCE(EXCLUDED.tracker_status,tasks.tracker_status),
                      tracker_comments=COALESCE(EXCLUDED.tracker_comments,tasks.tracker_comments),
                      last_updated=now()
                    """, key, row.get("title"), blankToNull(row.get("description")), assigneeId, actorId,
                    blankToNull(row.get("department")), priority, status, dueDate, deliveryDate, progress,
                    trackerStatus, blankToNull(row.get("trackerComments")),
                    blank(row.get("department")), blank(row.get("priority")), blank(row.get("status")));
            long savedId = taskId == null ? jdbc.queryForObject("SELECT id FROM tasks WHERE lower(task_key)=lower(?)", Long.class, key) : taskId;
                    syncTaskAssignees(savedId, assigneeIds, actorId);
                    if (!new HashSet<>(previousAssignees).equals(new HashSet<>(assigneeIds))) {
                assignmentNotifications.add(savedId);
            }
            if (taskId != null && !Objects.equals(oldDueDate, dueDate) && oldDueDate != null && dueDate != null) {
                long shift = ReminderShift.days(oldDueDate, dueDate);
                jdbc.update("""
                        UPDATE reminders SET remind_at=remind_at + (? * interval '1 day')
                        WHERE task_id=? AND completed=false AND remind_at > now()
                        """, shift, savedId);
            }
            jdbc.update("INSERT INTO task_history(task_id,actor_id,action,details) VALUES(?,?,?,?)",
                    savedId, actorId, taskId == null ? "IMPORTED" : "REFRESHED", "Imported from Excel: " + key);
            String notification = (taskId == null ? "New task imported from Excel: " : "Task updated from Excel: ")
                    + row.get("title");
            for (Long assignedUserId : assigneeIds) {
                jdbc.update("INSERT INTO notifications(user_id,task_id,channel,message) VALUES(?,?,'IN_APP',?)",
                        assignedUserId, savedId, notification);
            }
            upserted++;
        }
        teams.sendTaskAssignmentNotifications(assignmentNotifications);
        if (errors.isEmpty()) previews.remove(previewId);
        events.publish("import");
        return Map.of("upserted", upserted, "errors", errors);
    }

    private Map<String, String> autoMap(Map<String, Integer> columns) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String field : FIELDS) {
            String match = columns.keySet().stream().filter(header -> normalize(header).equals(normalize(field)) ||
                    aliases(field).contains(normalize(header))).findFirst().orElse(null);
            if (match != null) result.put(field, match);
        }
        return result;
    }

    private List<String> aliases(String field) {
        return switch (field) {
            case "taskKey" -> List.of("taskid", "taskkey", "trackernumber", "trackernum", "id", "key");
            case "title" -> List.of("task", "taskname", "taskcrdescription", "name", "title");
            case "description" -> List.of("details", "description");
            case "assignee" -> List.of("assignedemployee", "assignee", "owner", "assignedto");
            case "priority" -> List.of("priority", "severity");
            case "status" -> List.of("status", "state", "taskstatus");
            case "dueDate" -> List.of("duedate", "deadline", "targetdeliverydate");
            case "deliveryDate" -> List.of("deliverydate", "taskdeliverydate");
            case "progress" -> List.of("progress", "taskprogress", "progresspercent");
            case "trackerComments" -> List.of("comments", "comment", "trackercomments");
            case "department" -> List.of("team", "department");
            default -> List.of();
        };
    }

    private String normalize(String value) { return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }

    private Map<String, Object> validate(Map<String, String> row) {
        List<String> errors = new ArrayList<>();
        if (blank(row.get("taskKey"))) errors.add("Task ID is required");
        if (blank(row.get("title"))) errors.add("Title is required");
        if (!blank(row.get("priority")) && !List.of("P1","P2","P3","P4","HIGH","MEDIUM","LOW").contains(row.get("priority").toUpperCase())) {
            errors.add("Priority must be P1-P4, High, Medium, or Low");
        }
        String mappedStatus = blank(row.get("status")) ? "NOT_STARTED" : internalStatus(row.get("status"));
        if (mappedStatus == null) {
            errors.add("Status is not recognized");
        }
        if (!blank(row.get("dueDate"))) {
            try { LocalDate.parse(row.get("dueDate")); }
            catch (DateTimeParseException exception) { errors.add("Due date must be YYYY-MM-DD"); }
        }
        if (!blank(row.get("deliveryDate"))) {
            try { LocalDate.parse(row.get("deliveryDate")); }
            catch (DateTimeParseException exception) { errors.add("Task delivery date must be YYYY-MM-DD"); }
        }
        if (!blank(row.get("progress"))) {
            try { parseProgress(row.get("progress")); }
            catch (IllegalArgumentException exception) { errors.add(exception.getMessage()); }
        }
        List<Long> resolvedAssignees = blank(row.get("assignee"))
                ? List.of() : resolveAssigneeIds(row.get("assignee"));
        if (!blank(row.get("assignee")) && resolvedAssignees == null) {
            errors.add("One or more assigned names do not match a unique employee; review the assignment");
        }
        Map<String, Object> result = new LinkedHashMap<>(row);
        result.put("resolvedAssigneeIds", resolvedAssignees == null ? List.of() : resolvedAssignees);
        result.put("dashboardStatus", mappedStatus == null ? "" : mappedStatus);
        result.put("errors", errors);
        return result;
    }

    private Map<String, String> mapRow(Map<String, String> raw, Map<String, String> mapping) {
        Map<String, String> output = new LinkedHashMap<>();
        for (String field : FIELDS) output.put(field, raw.getOrDefault(mapping.get(field), ""));
        return output;
    }

    private List<Long> resolveAssigneeIds(String nameOrEmail) {
        if (blank(nameOrEmail)) return null;
        Long exact = findAssignee(nameOrEmail);
        if (exact != null) return List.of(exact);
        String[] names = nameOrEmail.trim().split("(?i)\\s*(?:/|;|,|&|\\band\\b)\\s*");
        if (names.length < 2) return null;
        LinkedHashSet<Long> matches = new LinkedHashSet<>();
        for (String name : names) {
            Long id = findAssignee(name);
            if (id == null) return null;
            matches.add(id);
        }
        return new ArrayList<>(matches);
    }

    private Long findAssignee(String nameOrEmail) {
        List<Long> matches = jdbc.query("""
                SELECT id FROM users
                WHERE role='EMPLOYEE' AND (lower(email)=lower(?) OR lower(display_name)=lower(?))
                """, (rs, rowNum) -> rs.getLong(1), nameOrEmail.trim(), nameOrEmail.trim());
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private List<Long> taskAssignees(long taskId) {
        return jdbc.query("SELECT user_id FROM task_assignees WHERE task_id=? ORDER BY assigned_at,user_id",
                (rs, rowNum) -> rs.getLong(1), taskId);
    }

    private void syncTaskAssignees(long taskId, List<Long> userIds, long actorId) {
        jdbc.update("DELETE FROM task_assignees WHERE task_id=?", taskId);
        for (Long userId : userIds) {
            jdbc.update("""
                    INSERT INTO task_assignees(task_id,user_id,assigned_by_id)
                    VALUES(?,?,?) ON CONFLICT (task_id,user_id) DO NOTHING
                    """, taskId, userId, actorId);
        }
    }
    private void requireManager(HttpServletRequest request) {
        long userId = (long) request.getAttribute("userId");
        String role = jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, userId);
        if ("EMPLOYEE".equals(role)) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "Only managers and admins can import tasks");
    }
    private String blankToNull(String value) { return blank(value) ? null : value; }
    private boolean blank(String value) { return value == null || value.isBlank(); }
    private int parseProgress(String value) {
        String normalized = value.trim().replaceAll("%$", "").trim();
        try {
            int progress = Integer.parseInt(normalized);
            if (progress < 0 || progress > 100) throw new NumberFormatException();
            return progress;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Task progress must be a whole percentage from 0 to 100");
        }
    }
    private String normalizedPriority(String value) {
        if (blank(value)) return "P3";
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "HIGH" -> "P2";
            case "MEDIUM" -> "P3";
            case "LOW" -> "P4";
            default -> value.trim().toUpperCase(Locale.ROOT);
        };
    }
    private String normalizedStatus(String value) {
        return blank(value) ? "NOT_STARTED" : internalStatus(value);
    }
    private String internalStatus(String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        if (normalized.startsWith("CLOSED") || normalized.equals("DONE") || normalized.equals("COMPLETED")) {
            return "COMPLETED";
        }
        return switch (normalized) {
            case "NOT_STARTED" -> "NOT_STARTED";
            case "IN_PROGRESS", "WITH_DEV", "IN_DEV", "DEVELOPMENT", "MOVE_TO_UAT", "UAT" -> "IN_PROGRESS";
            case "ON_HOLD", "HOLD" -> "ON_HOLD";
            case "BLOCKED" -> "BLOCKED";
            case "COMPLETED" -> "COMPLETED";
            case "NEW", "OPEN", "PENDING" -> "NOT_STARTED";
            default -> null;
        };
    }

    private record Preview(List<Map<String, String>> sourceRows, Map<String, String> mapping) {}
    private record IndexedRow(int index, Map<String, String> row) {}
}
