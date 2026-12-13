package com.pulse.statusagent.agent;

public class TeamsChannelNotReadyException extends IllegalStateException {
    public TeamsChannelNotReadyException(String message) {
        super(message);
    }
}
