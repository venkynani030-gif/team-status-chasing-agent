package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/teams/activities")
@ConditionalOnProperty(prefix = "app.teams", name = "transport", havingValue = "botframework")
public class BotFrameworkActivityController {
    private final BotFrameworkJwtAuthenticator authenticator;
    private final BotFrameworkActivityService activities;
    private final BotFrameworkTeamsMessagingClient teams;

    public BotFrameworkActivityController(
            BotFrameworkJwtAuthenticator authenticator,
            BotFrameworkActivityService activities,
            BotFrameworkTeamsMessagingClient teams) {
        this.authenticator = authenticator;
        this.activities = activities;
        this.teams = teams;
    }

    @PostMapping
    public ResponseEntity<Void> receive(
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @RequestBody JsonNode activity) {
        authenticator.validate(authorization, activity);
        String type = activity.path("type").asText("");
        boolean teamActivity = !activity.path("channelData").path("team").path("id").asText("").isBlank();
        if (teamActivity) {
            boolean configuredChannel = teams.captureChannelConversation(activity);
            if (!"message".equals(type) || !configuredChannel) return ResponseEntity.ok().build();
            String response = activities.processChannel(activity);
            teams.replyToActivity(activity, response);
            return ResponseEntity.ok().build();
        }
        if (!"message".equals(type)) return ResponseEntity.ok().build();
        String response = activities.process(activity);
        teams.replyToActivity(activity, response);
        return ResponseEntity.ok().build();
    }
}
