package com.pulse.statusagent;

import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Component
public class SeedData implements CommandLineRunner {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;

    public SeedData(JdbcTemplate jdbc, PasswordEncoder encoder) {
        this.jdbc = jdbc; this.encoder = encoder;
    }

    @Override
    public void run(String... args) {
        if (jdbc.queryForObject("SELECT count(*) FROM users", Integer.class) > 0) return;
        List<UserSeed> users = List.of(
                new UserSeed("Alex Morgan", "alex@pulse.demo", "MANAGER", "Product"),
                new UserSeed("Sam Rivera", "sam@pulse.demo", "ADMIN", "Operations"),
                new UserSeed("Jordan Lee", "jordan@pulse.demo", "EMPLOYEE", "Product"),
                new UserSeed("Priya Patel", "priya@pulse.demo", "EMPLOYEE", "Engineering"),
                new UserSeed("Marcus Chen", "marcus@pulse.demo", "EMPLOYEE", "Engineering"),
                new UserSeed("Taylor Brooks", "taylor@pulse.demo", "EMPLOYEE", "Design"),
                new UserSeed("Casey Kim", "casey@pulse.demo", "EMPLOYEE", "Operations"),
                new UserSeed("Riley James", "riley@pulse.demo", "EMPLOYEE", "Product"));
        for (UserSeed user : users) {
            jdbc.update("""
                    INSERT INTO users(display_name,email,password_hash,role,department,timezone)
                    VALUES(?,?,?,?,?,'America/Los_Angeles')
                    """, user.name(), user.email(), encoder.encode("demo1234"), user.role(), user.department());
        }
        Map<String, Long> ids = jdbc.query("SELECT id,email FROM users", rs -> {
            var result = new java.util.HashMap<String, Long>();
            while (rs.next()) result.put(rs.getString("email"), rs.getLong("id"));
            return result;
        });
        long manager = ids.get("alex@pulse.demo");
        long[] assignees = {
                ids.get("jordan@pulse.demo"), ids.get("priya@pulse.demo"), ids.get("marcus@pulse.demo"),
                ids.get("taylor@pulse.demo"), ids.get("casey@pulse.demo"), ids.get("riley@pulse.demo")
        };
        String[] titles = {
                "Review rate table formatter PR", "Move Build to UAT", "Finalize onboarding email copy",
                "Confirm Q4 partner launch checklist", "Triage mobile regression reports", "Update the API integration guide",
                "Prepare customer advisory deck", "Validate billing export edge cases", "Ship settings page refresh",
                "Review data retention proposal", "Publish support handoff notes", "Complete analytics event audit",
                "Test new notification preferences", "Coordinate design QA for dashboard", "Document deployment rollback steps",
                "Reconcile vendor usage report", "Check accessibility findings", "Confirm staging environment access",
                "Prepare weekly product metrics", "Close out sprint action items"
        };
        LocalDate today = LocalDate.now();
        for (int i = 0; i < titles.length; i++) {
            String priority = i == 0 ? "P1" : i < 5 ? "P2" : i < 14 ? "P3" : "P4";
            String status = i == 3 ? "BLOCKED" : i == 5 || i == 7 || i == 9 ? "IN_PROGRESS" :
                    i == 12 ? "COMPLETED" : "NOT_STARTED";
            LocalDate due = today.plusDays((i % 7) - 2);
            jdbc.update("""
                    INSERT INTO tasks(task_key,title,description,assignee_id,assigned_by_id,department,priority,status,start_date,due_date,notes)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, "PULSE-" + (1001 + i), titles[i],
                    "Coordinate with the team and share a concise progress update when ready.",
                    assignees[i % assignees.length], manager, users.get((i % assignees.length) + 2).department(),
                    priority, status, today.minusDays(3), due, "Seeded demo task");
            Long taskId = jdbc.queryForObject("SELECT id FROM tasks WHERE task_key=?", Long.class,
                    "PULSE-" + (1001 + i));
            jdbc.update("INSERT INTO task_assignees(task_id,user_id,assigned_by_id) VALUES(?,?,?)",
                    taskId, assignees[i % assignees.length], manager);
        }
        Long p1Task = jdbc.queryForObject("SELECT id FROM tasks WHERE task_key='PULSE-1001'", Long.class);
        jdbc.update("INSERT INTO reminders(task_id,user_id,title,remind_at) VALUES(?,?,?,now()+interval '1 hour')",
                p1Task, assignees[0], "Check in on Review rate table formatter PR");
    }

    private record UserSeed(String name, String email, String role, String department) {}
}
