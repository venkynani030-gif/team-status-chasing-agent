package com.pulse.statusagent.task;

import com.pulse.statusagent.agent.ReplyParser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class TaskController {
    private final TaskService service;
    private final ReplyParser parser;
    private final JdbcTemplate jdbc;

    public TaskController(TaskService service, ReplyParser parser, JdbcTemplate jdbc) {
        this.service = service; this.parser = parser; this.jdbc = jdbc;
    }

    @GetMapping("/tasks")
    public List<Map<String, Object>> tasks(HttpServletRequest request, @RequestParam(required = false) String q,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String priority) {
        return service.tasks(userId(request), role(request), q, status, priority);
    }

    @PostMapping("/tasks")
    public Map<String, Object> create(@RequestBody Map<String, Object> input, HttpServletRequest request) {
        requireManager(request);
        return service.create(input, userId(request));
    }

    @PatchMapping("/tasks/{id}")
    public Map<String, Object> update(@PathVariable long id, @RequestBody Map<String, Object> input,
                                       HttpServletRequest request) {
        if ("EMPLOYEE".equals(role(request))) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "Employees update status through the status action");
        }
        return service.update(id, input, userId(request));
    }

    @PostMapping("/tasks/{id}/status")
    public Map<String, Object> status(@PathVariable long id, @Valid @RequestBody StatusRequest input,
                                      HttpServletRequest request) {
        if ("EMPLOYEE".equals(role(request))) {
            if (!isAssigned(id, userId(request))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "You can update status only on your own tasks");
            }
        }
        return service.applyStatus(id, userId(request), input.reply(), "DASHBOARD", parser);
    }

    @GetMapping("/tasks/{id}/comments")
    public List<Map<String, Object>> comments(@PathVariable long id, HttpServletRequest request) {
        requireOwnTaskForEmployee(id, request);
        return service.comments(id);
    }

    @PostMapping("/tasks/{id}/comments")
    public Map<String, Object> comment(@PathVariable long id, @RequestBody Map<String, String> input,
                                       HttpServletRequest request) {
        if ("EMPLOYEE".equals(role(request))) {
            if (!isAssigned(id, userId(request))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "You can comment only on your own tasks");
            }
        }
        service.addComment(id, userId(request), input.get("body"));
        return Map.of("ok", true);
    }

    @GetMapping("/tasks/{id}/history")
    public List<Map<String, Object>> history(@PathVariable long id, HttpServletRequest request) {
        requireOwnTaskForEmployee(id, request);
        return service.history(id);
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(HttpServletRequest request) {
        return service.summary(userId(request), role(request));
    }

    @GetMapping("/users")
    public List<Map<String, Object>> users() {
        return jdbc.queryForList("SELECT id,display_name AS name,email,role,department,timezone FROM users ORDER BY display_name");
    }

    @GetMapping("/notifications")
    public List<Map<String, Object>> notifications(HttpServletRequest request) {
        return jdbc.queryForList("""
                SELECT id,message,read,created_at,task_id FROM notifications WHERE user_id=? ORDER BY created_at DESC LIMIT 50
                """, userId(request));
    }

    @PostMapping("/notifications/{id}/read")
    public Map<String, Object> markRead(@PathVariable long id, HttpServletRequest request) {
        jdbc.update("UPDATE notifications SET read=true WHERE id=? AND user_id=?", id, userId(request));
        return Map.of("ok", true);
    }

    private long userId(HttpServletRequest request) { return (long) request.getAttribute("userId"); }
    private String role(HttpServletRequest request) {
        return jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, userId(request));
    }
    private void requireManager(HttpServletRequest request) {
        if ("EMPLOYEE".equals(role(request))) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "Only managers and admins can create tasks");
        }
    }
    private void requireOwnTaskForEmployee(long taskId, HttpServletRequest request) {
        if ("EMPLOYEE".equals(role(request)) && !isAssigned(taskId, userId(request))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "Employees can view activity only on their own tasks");
        }
    }

    private boolean isAssigned(long taskId, long userId) {
        Boolean assigned = jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM task_assignees WHERE task_id=? AND user_id=?)",
                Boolean.class, taskId, userId);
        return Boolean.TRUE.equals(assigned);
    }

    public record StatusRequest(@NotBlank String reply) {}
}
