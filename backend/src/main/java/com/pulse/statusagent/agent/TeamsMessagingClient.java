package com.pulse.statusagent.agent;

import java.util.List;
import java.util.Map;

public interface TeamsMessagingClient {
    void sendConsolidatedPing(long userId, List<Map<String, Object>> tasks, String message);

    void sendTaskAssignmentNotifications(List<Long> taskIds);

    void sendBlockerHelpNotification(long taskId, long requesterId, long helperId);

    boolean sharedChannelEnabled();
}
