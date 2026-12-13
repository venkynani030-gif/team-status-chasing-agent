package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulse.statusagent.events.EventStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class BotFrameworkTeamsMessagingClientTest {
    private static final String CONVERSATION_REFERENCE = """
            {
              "serviceUrl":"https://smba.trafficmanager.net/amer/",
              "channelId":"msteams",
              "conversation":{"id":"conversation-1","tenantId":"tenant-1"},
              "bot":{"id":"bot-1","name":"TeamsStatus-ChasingAgent"},
              "user":{"id":"user-1","aadObjectId":"aad-user-1"}
            }
            """;

    @Test
    void obtainsTokenAndSendsProactiveActivityToStoredConversation() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EventStream events = mock(EventStream.class);
        when(jdbc.query(eq("SELECT teams_conversation_ref FROM users WHERE id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(7L)))
                .thenReturn(List.of(CONVERSATION_REFERENCE));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://login.microsoftonline.com/tenant-1/oauth2/v2.0/token"))
                .andExpect(method(POST))
                .andExpect(content().contentType(APPLICATION_FORM_URLENCODED))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("client_id=bot-1")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("scope=https%3A%2F%2Fapi.botframework.com%2F.default")))
                .andRespond(withSuccess("""
                        {"access_token":"connector-token","expires_in":3600,"token_type":"Bearer"}
                        """, APPLICATION_JSON));
        server.expect(requestTo("https://smba.trafficmanager.net/amer/v3/conversations/conversation-1/activities"))
                .andExpect(method(POST))
                .andExpect(header("Authorization", "Bearer connector-token"))
                .andExpect(content().contentType(APPLICATION_JSON))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"text\":\"Status update requested\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"channelId\":\"msteams\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("application/vnd.microsoft.card.adaptive")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"type\":\"Action.Submit\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"taskId\":91")))
                .andRespond(withSuccess("{}", APPLICATION_JSON));

        BotFrameworkTeamsMessagingClient client = new BotFrameworkTeamsMessagingClient(
                jdbc, events, builder, new ObjectMapper(), "bot-1", "client-secret-value", "tenant-1", "", "", "");
        client.sendConsolidatedPing(7L, List.of(Map.of(
                "id", 91L, "task_key", "PULSE-1001", "title", "Review PR", "priority", "P1",
                "due_date", "2026-12-10")), "Status update requested");

        server.verify();
        verify(jdbc).update("INSERT INTO agent_pings(user_id,task_id,message) VALUES(?,?,?)",
                7L, 91L, "Status update requested");
        verify(jdbc).update("INSERT INTO notifications(user_id,message,channel) VALUES(?,?,'TEAMS')",
                7L, "Status update requested");
        verify(events).publish("ping");
    }

    @Test
    void refusesToSendWhenNoConversationHasBeenOnboarded() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq("SELECT teams_conversation_ref FROM users WHERE id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(7L)))
                .thenReturn(List.of());
        BotFrameworkTeamsMessagingClient client = new BotFrameworkTeamsMessagingClient(
                jdbc, mock(EventStream.class), RestClient.builder(), new ObjectMapper(),
                "bot-1", "client-secret-value", "tenant-1", "", "", "");

        assertThrows(IllegalStateException.class,
                () -> client.sendConsolidatedPing(7L, List.of(Map.of("id", 91L)), "Check in"));
    }

    @Test
    void rejectsUntrustedServiceUrlsFromStoredReferences() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String untrustedReference = CONVERSATION_REFERENCE.replace(
                "https://smba.trafficmanager.net/amer/", "http://127.0.0.1:8080/");
        when(jdbc.query(eq("SELECT teams_conversation_ref FROM users WHERE id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(7L)))
                .thenReturn(List.of(untrustedReference));
        BotFrameworkTeamsMessagingClient client = new BotFrameworkTeamsMessagingClient(
                jdbc, mock(EventStream.class), RestClient.builder(), new ObjectMapper(),
                "bot-1", "client-secret-value", "tenant-1", "", "", "");

        assertThrows(IllegalArgumentException.class,
                () -> client.sendConsolidatedPing(7L, List.of(Map.of("id", 91L)), "Check in"));
    }

    @Test
    void doesNotRecordPingWhenConnectorRejectsTheActivity() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EventStream events = mock(EventStream.class);
        when(jdbc.query(eq("SELECT teams_conversation_ref FROM users WHERE id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(7L)))
                .thenReturn(List.of(CONVERSATION_REFERENCE));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://login.microsoftonline.com/tenant-1/oauth2/v2.0/token"))
                .andRespond(withSuccess("""
                        {"access_token":"connector-token","expires_in":3600,"token_type":"Bearer"}
                        """, APPLICATION_JSON));
        server.expect(requestTo("https://smba.trafficmanager.net/amer/v3/conversations/conversation-1/activities"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        BotFrameworkTeamsMessagingClient client = new BotFrameworkTeamsMessagingClient(
                jdbc, events, builder, new ObjectMapper(), "bot-1", "client-secret-value", "tenant-1", "", "", "");

        assertThrows(RuntimeException.class,
                () -> client.sendConsolidatedPing(7L, List.of(Map.of("id", 91L)), "Check in"));
        server.verify();
        verify(jdbc, org.mockito.Mockito.never()).update(anyString(), org.mockito.ArgumentMatchers.<Object[]>any());
        verify(events, org.mockito.Mockito.never()).publish("ping");
    }

    @Test
    void registersConfiguredChannelAndPostsAssignedEmployeeCheckinThere() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EventStream events = mock(EventStream.class);
        ObjectMapper mapper = new ObjectMapper();
        String channelReference = """
                {
                  "serviceUrl":"https://smba.trafficmanager.net/amer/",
                  "channelId":"msteams",
                  "conversation":{"id":"channel-conversation","tenantId":"tenant-1"},
                  "bot":{"id":"bot-1","name":"TeamsStatus-ChasingAgent"}
                }
                """;
        when(jdbc.query(eq("""
                        SELECT conversation_ref FROM teams_channel_conversations
                        WHERE tenant_id=? AND team_id=? AND channel_id=?
                        """),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
                eq("tenant-1"), eq("team-1"), eq("channel-1")))
                .thenReturn(List.of(channelReference));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://login.microsoftonline.com/tenant-1/oauth2/v2.0/token"))
                .andRespond(withSuccess("""
                        {"access_token":"connector-token","expires_in":3600,"token_type":"Bearer"}
                        """, APPLICATION_JSON));
        server.expect(requestTo("https://smba.trafficmanager.net/amer/v3/conversations/channel-conversation/activities"))
                .andExpect(method(POST))
                .andExpect(header("Authorization", "Bearer connector-token"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"text\":\"Status check-in for Venkat (venkateshm@ibaseit.com)")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("PULSE-1001")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("venkateshm@ibaseit.com")))
                .andRespond(withSuccess("{}", APPLICATION_JSON));

        BotFrameworkTeamsMessagingClient client = new BotFrameworkTeamsMessagingClient(
                jdbc, events, builder, mapper, "bot-1", "client-secret-value", "tenant-1", "",
                "team-1", "channel-1");
        var channelActivity = mapper.readTree("""
                {
                  "type":"message",
                  "id":"activity-1",
                  "serviceUrl":"https://smba.trafficmanager.net/amer/",
                  "channelId":"msteams",
                  "conversation":{"id":"channel-conversation","tenantId":"tenant-1"},
                  "recipient":{"id":"bot-1","name":"TeamsStatus-ChasingAgent"},
                  "from":{"id":"user-1","aadObjectId":"aad-user-1"},
                  "channelData":{
                    "team":{"id":"team-1"},
                    "channel":{"id":"channel-1"},
                    "tenant":{"id":"tenant-1"}
                  }
                }
                """);

        org.junit.jupiter.api.Assertions.assertTrue(client.captureChannelConversation(channelActivity));
        String checkInMessage = "Hi! I’m collecting task updates for your lead.\n" +
                "Assignee: Venkat (venkateshm@ibaseit.com)\n\n" +
                "• PULSE-1001 — Review PR (P1, due 2026-12-15)\n\n" +
                "Reply in this thread and @mention the bot with a task ID and status.";
        client.sendConsolidatedPing(7L, List.of(Map.of(
                "id", 91L, "task_key", "PULSE-1001", "title", "Review PR", "priority", "P1",
                "due_date", "2026-12-15", "assignee", "Venkat", "assignee_email", "venkateshm@ibaseit.com")),
                checkInMessage);

        server.verify();
        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("INSERT INTO teams_channel_conversations"),
                eq("tenant-1"), eq("team-1"), eq("channel-1"),
                org.mockito.ArgumentMatchers.contains("\"id\":\"channel-conversation\""));
        verify(jdbc).update("INSERT INTO agent_pings(user_id,task_id,message) VALUES(?,?,?)",
                7L, 91L, checkInMessage);
        verify(events).publish("ping");
    }
}
