package com.pulse.statusagent.agent;

public class TeamsNotLinkedException extends IllegalStateException {
    public TeamsNotLinkedException(long userId) {
        super("No Teams conversation is registered for user " + userId +
                ". The employee must install and open the bot, then link their account.");
    }
}
