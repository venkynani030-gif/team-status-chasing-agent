package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulse.statusagent.agent.AgentService;
import com.pulse.statusagent.agent.TeamsAccountLinkService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

class BotFrameworkActivityServiceTest {
    private static final String ACTIVITY_INSERT = """
            INSERT INTO teams_inbound_activities(tenant_id,aad_object_id,activity_id)
            VALUES(?,?,?) ON CONFLICT DO NOTHING
            """;

    @Test
    void processesTextOnlyForTheMappedTeamsIdentity() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService links = mock(TeamsAccountLinkService.class);
        AgentService agent = mock(AgentService.class);
        when(jdbc.update(eq(ACTIVITY_INSERT), any(Object[].class))).thenReturn(1);
        when(jdbc.query(eq("""
                SELECT id FROM users WHERE teams_tenant_id=? AND teams_aad_object_id=?
                """), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(), eq("tenant-1"), eq("aad-user-1")))
                .thenReturn(List.of(41L));
        when(agent.processVerifiedTeamsReply(41L, "PULSE-1001 blocked, waiting on data"))
                .thenReturn("Recorded Blocked for PULSE-1001.");

        BotFrameworkActivityService service = new BotFrameworkActivityService(jdbc, links, agent);
        String response = service.process(new ObjectMapper().readTree("""
                {
                  "id":"activity-1",
                  "type":"message",
                  "serviceUrl":"https://smba.trafficmanager.net/amer/",
                  "from":{"id":"user-1","aadObjectId":"AAD-USER-1"},
                  "recipient":{"id":"bot-channel-id"},
                  "conversation":{"id":"conversation-1","tenantId":"TENANT-1"},
                  "text":"PULSE-1001 blocked, waiting on data"
                }
                """));

        assertEquals("Recorded Blocked for PULSE-1001.", response);
        verify(agent).processVerifiedTeamsReply(41L, "PULSE-1001 blocked, waiting on data");
        verify(links, never()).linkFromActivity(any(), any(), any(), any());
    }

    @Test
    void returnsCachedResponseForDuplicateConnectorActivity() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService links = mock(TeamsAccountLinkService.class);
        AgentService agent = mock(AgentService.class);
        when(jdbc.update(eq(ACTIVITY_INSERT), any(Object[].class))).thenReturn(0);
        when(jdbc.query(eq("""
                SELECT response_text FROM teams_inbound_activities
                WHERE tenant_id=? AND aad_object_id=? AND activity_id=?
                """), org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
                eq("tenant-1"), eq("aad-user-1"), eq("activity-1")))
                .thenReturn(List.of("Already recorded."));

        BotFrameworkActivityService service = new BotFrameworkActivityService(jdbc, links, agent);
        String response = service.process(new ObjectMapper().readTree("""
                {
                  "id":"activity-1",
                  "type":"message",
                  "serviceUrl":"https://smba.trafficmanager.net/amer/",
                  "from":{"id":"user-1","aadObjectId":"aad-user-1"},
                  "recipient":{"id":"bot-channel-id"},
                  "conversation":{"id":"conversation-1","tenantId":"tenant-1"},
                  "text":"PULSE-1001 completed"
                }
                """));

        assertEquals("Already recorded.", response);
        verify(agent, never()).processVerifiedTeamsReply(anyLong(), any());
    }

    @Test
    void routesAdaptiveCardActionToTheTaskStatusHandler() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService links = mock(TeamsAccountLinkService.class);
        AgentService agent = mock(AgentService.class);
        when(jdbc.update(eq(ACTIVITY_INSERT), any(Object[].class))).thenReturn(1);
        when(jdbc.query(eq("""
                SELECT id FROM users WHERE teams_tenant_id=? AND teams_aad_object_id=?
                """), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(), eq("tenant-1"), eq("aad-user-1")))
                .thenReturn(List.of(41L));
        when(agent.processVerifiedTeamsButtonReply(41L, 91L, "BLOCKED"))
                .thenReturn("Recorded Blocked for PULSE-1001.");

        BotFrameworkActivityService service = new BotFrameworkActivityService(jdbc, links, agent);
        String response = service.process(new ObjectMapper().readTree("""
                {
                  "id":"activity-button",
                  "type":"message",
                  "serviceUrl":"https://smba.trafficmanager.net/amer/",
                  "from":{"id":"user-1","aadObjectId":"aad-user-1"},
                  "recipient":{"id":"bot-channel-id"},
                  "conversation":{"id":"conversation-1","tenantId":"tenant-1"},
                  "value":{"taskId":91,"status":"BLOCKED"}
                }
                """));

        assertEquals("Recorded Blocked for PULSE-1001.", response);
        verify(agent).processVerifiedTeamsButtonReply(41L, 91L, "BLOCKED");
    }

    @Test
    void channelHelperCommandRequiresLinkedAssigneeAndRequestsWorkspaceHelper() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TeamsAccountLinkService links = mock(TeamsAccountLinkService.class);
        AgentService agent = mock(AgentService.class);
        when(jdbc.update(eq(ACTIVITY_INSERT), any(Object[].class))).thenReturn(1);
        when(jdbc.query(eq("""
                SELECT id FROM users WHERE teams_tenant_id=? AND teams_aad_object_id=?
                """), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(), eq("tenant-1"), eq("aad-user-1")))
                .thenReturn(List.of(41L));
        when(jdbc.query(eq("""
                SELECT t.id FROM tasks t JOIN task_assignees ta ON ta.task_id=t.id
                WHERE lower(t.task_key)=lower(?) AND ta.user_id=?
                """), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(), eq("PULSE-1001"), eq(41L)))
                .thenReturn(List.of(91L));
        when(agent.askBlockerOwner(41L, 91L, "helper@ibaseit.com"))
                .thenReturn(Map.of("owner", "Helper Person", "email", "helper@ibaseit.com"));

        BotFrameworkActivityService service = new BotFrameworkActivityService(jdbc, links, agent);
        String response = service.processChannel(new ObjectMapper().readTree("""
                {
                  "id":"activity-help",
                  "type":"message",
                  "serviceUrl":"https://smba.trafficmanager.net/amer/",
                  "from":{"id":"user-1","aadObjectId":"aad-user-1"},
                  "recipient":{"id":"bot-channel-id"},
                  "conversation":{"id":"channel-conversation","tenantId":"tenant-1"},
                  "text":"<at>Teams Status-Chasing Agent</at> HELP PULSE-1001 helper@ibaseit.com"
                }
                """));

        assertEquals("Asked Helper Person (helper@ibaseit.com) to help with PULSE-1001. The request was posted in this shared channel.",
                response);
        verify(agent).askBlockerOwner(41L, 91L, "helper@ibaseit.com");
        verify(links, never()).linkFromActivity(any(), any(), any(), any());
    }
}
