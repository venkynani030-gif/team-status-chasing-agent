package com.pulse.statusagent.agent;

import com.pulse.statusagent.events.EventStream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "app.teams", name = "transport", havingValue = "simulator", matchIfMissing = true)
public class SimulatorTeamsMessagingClient implements TeamsMessagingClient {
    private final JdbcTemplate jdbc;
    private final EventStream events;

    public SimulatorTeamsMessagingClient(JdbcTemplate jdbc, EventStream events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    @Override
    public void sendConsolidatedPing(long userId, List<Map<String, Object>> tasks, String message) {
        for (Map<String, Object> task : tasks) {
            jdbc.update("INSERT INTO agent_pings(user_id,task_id,message) VALUES(?,?,?)",
                    userId, task.get("id"), message);
        }
        jdbc.update("INSERT INTO notifications(user_id,message) VALUES(?,?)", userId, message);
        events.publish("ping");
    }

    @Override
    public void sendTaskAssignmentNotifications(List<Long> taskIds) {}

    @Override
    public void sendBlockerHelpNotification(long taskId, long requesterId, long helperId) {}

    @Override
    public boolean sharedChannelEnabled() {
        return false;
    }
}
