package com.pulse.statusagent.agent;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

final class TeamsServiceUrl {
    private static final Set<String> ALLOWED_HOSTS = Set.of(
            "smba.trafficmanager.net",
            "smba.infra.gcc.teams.microsoft.com",
            "smba.infra.gov.teams.microsoft.us",
            "smba.infra.dod.teams.microsoft.us"
    );

    private TeamsServiceUrl() {}

    static URI requireApproved(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid Teams service URL", exception);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null
                || !ALLOWED_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))
                || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getQuery() != null
                || uri.getFragment() != null) {
            throw new IllegalArgumentException("Unapproved Teams service URL");
        }
        return uri;
    }
}
