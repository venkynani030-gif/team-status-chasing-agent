package com.pulse.statusagent.agent;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/teams/simulator")
public class AgentController {
    private final AgentService agent;
    private final JdbcTemplate jdbc;

    public AgentController(AgentService agent, JdbcTemplate jdbc) { this.agent = agent; this.jdbc = jdbc; }

    @GetMapping("/users")
    public List<Map<String, Object>> users() {
        return jdbc.queryForList("SELECT id,display_name AS name,email FROM users WHERE role='EMPLOYEE' ORDER BY display_name");
    }

    @GetMapping("/inbox/{userId}")
    public List<Map<String, Object>> inbox(@PathVariable long userId, HttpServletRequest request) {
        requireSelfOrLead(userId, request);
        return agent.inbox(userId);
    }

    @GetMapping("/recorded/{userId}")
    public Map<String, Object> recorded(@PathVariable long userId, HttpServletRequest request) {
        requireSelfOrLead(userId, request);
        return agent.recorded(userId);
    }

    @PostMapping("/ping/{userId}")
    public Map<String, Object> ping(@PathVariable long userId, HttpServletRequest request) {
        requireLead(request);
        return agent.sendNow(userId);
    }

    @PostMapping("/reply")
    public Map<String, Object> reply(@Valid @RequestBody ReplyRequest body, HttpServletRequest request) {
        requireSelfOrLead(body.userId(), request);
        if (body.message().trim().matches("(?i)^/?what did you record\\??$")) {
            return Map.of("recorded", agent.recorded(body.userId()));
        }
        return agent.simulatorReply(body.userId(), body.taskId(), body.message());
    }

    @PostMapping("/ask-owner")
    public Map<String, Object> askOwner(@Valid @RequestBody BlockerRequest body, HttpServletRequest request) {
        requireSelfOrLead(body.userId(), request);
        return agent.askBlockerOwner(body.userId(), body.taskId(), body.owner());
    }

    @GetMapping("/escalations")
    public List<Map<String, Object>> escalations(HttpServletRequest request) {
        requireLead(request);
        return jdbc.queryForList("""
                SELECT e.id,e.reason,e.escalated_at,t.task_key,t.title,u.display_name AS assignee
                FROM escalation_events e JOIN tasks t ON t.id=e.task_id JOIN users u ON u.id=e.assignee_id
                ORDER BY e.escalated_at DESC LIMIT 20
                """);
    }

    @GetMapping("/silence")
    public List<Map<String, Object>> silentAssignees(HttpServletRequest request) {
        requireLead(request);
        return jdbc.queryForList("""
                SELECT u.id,u.display_name AS name,count(DISTINCT p.task_id) AS pending_count,
                       min(p.sent_at) AS waiting_since
                FROM agent_pings p JOIN users u ON u.id=p.user_id
                WHERE p.replied_at IS NULL AND p.escalated_at IS NULL
                GROUP BY u.id,u.display_name ORDER BY waiting_since
                """);
    }

    public record ReplyRequest(long userId, Long taskId, @NotBlank String message) {}
    public record BlockerRequest(long userId, long taskId, @NotBlank String owner) {}

    private void requireSelfOrLead(long targetId, HttpServletRequest request) {
        long actorId = (long) request.getAttribute("userId");
        String role = jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, actorId);
        if ("EMPLOYEE".equals(role) && targetId != actorId) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "Employees can access only their own chat");
        }
    }

    private void requireLead(HttpServletRequest request) {
        long actorId = (long) request.getAttribute("userId");
        String role = jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, actorId);
        if ("EMPLOYEE".equals(role)) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "This view is available to managers and admins");
    }
}
