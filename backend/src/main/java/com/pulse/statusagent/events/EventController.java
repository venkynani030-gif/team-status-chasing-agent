package com.pulse.statusagent.events;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class EventController {
    private final EventStream stream;
    public EventController(EventStream stream) { this.stream = stream; }

    @GetMapping("/events")
    public SseEmitter events() { return stream.subscribe(); }
}
