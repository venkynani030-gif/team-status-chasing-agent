package com.pulse.statusagent.agent;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/teams")
public class TeamsLinkController {
    private final TeamsAccountLinkService links;

    public TeamsLinkController(TeamsAccountLinkService links) {
        this.links = links;
    }

    @GetMapping("/link-status")
    public Map<String, Object> linkStatus(HttpServletRequest request) {
        return links.linkStatus(userId(request));
    }

    @PostMapping("/link-code")
    public Map<String, Object> createLinkCode(HttpServletRequest request) {
        return links.createLinkCode(userId(request));
    }

    private long userId(HttpServletRequest request) {
        Object userId = request.getAttribute("userId");
        if (!(userId instanceof Number number)) {
            throw new IllegalStateException("Authenticated user identity is missing");
        }
        return number.longValue();
    }
}
