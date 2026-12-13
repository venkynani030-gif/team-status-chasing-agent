package com.pulse.statusagent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "app.teams", name = "transport", havingValue = "botframework")
public class BotFrameworkJwtAuthenticator {
    private static final String ISSUER = "https://api.botframework.com";
    private static final String KEYS_URL = "https://login.botframework.com/v1/.well-known/keys";
    private static final Duration KEY_CACHE_DURATION = Duration.ofHours(12);
    private static final Duration CLOCK_SKEW = Duration.ofMinutes(5);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String botId;
    private volatile SigningKeys cachedKeys;
    private Instant nextUnknownKeyRefresh = Instant.EPOCH;

    public BotFrameworkJwtAuthenticator(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            @Value("${app.teams.bot-id:}") String botId) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        if (botId == null || botId.isBlank()) {
            throw new IllegalStateException("TEAMS_BOT_ID must be configured for Bot Framework activity validation");
        }
        this.botId = botId.trim();
    }

    public void validate(String authorization, JsonNode activity) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw unauthorized();
        }
        String token = authorization.substring(7).trim();
        if (token.isEmpty() || token.length() > 8192) {
            throw unauthorized();
        }

        try {
            SignedJWT signedJwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.RS256.equals(signedJwt.getHeader().getAlgorithm())) {
                throw unauthorized();
            }
            SigningKey key = signingKey(signedJwt.getHeader().getKeyID());
            if (key == null || !key.teamsEndorsed()
                    || !signedJwt.verify(new RSASSAVerifier(key.publicKey()))) {
                throw unauthorized();
            }

            var claims = signedJwt.getJWTClaimsSet();
            Instant now = Instant.now();
            var audiences = claims.getAudience();
            if (!ISSUER.equals(claims.getIssuer())
                    || audiences == null || !audiences.contains(botId)
                    || claims.getNotBeforeTime() == null
                    || claims.getExpirationTime() == null
                    || claims.getNotBeforeTime().toInstant().isAfter(now.plus(CLOCK_SKEW))
                    || claims.getExpirationTime().toInstant().isBefore(now.minus(CLOCK_SKEW))) {
                throw unauthorized();
            }

            String activityServiceUrl = activity.path("serviceUrl").asText("");
            String tokenServiceUrl = claims.getStringClaim("serviceUrl");
            if (activityServiceUrl.isBlank()
                    || !activityServiceUrl.equals(tokenServiceUrl)
                    || !"msteams".equals(activity.path("channelId").asText(""))) {
                throw unauthorized();
            }
            TeamsServiceUrl.requireApproved(activityServiceUrl);
        } catch (ParseException | JOSEException exception) {
            throw unauthorized();
        } catch (IllegalArgumentException exception) {
            throw unauthorized();
        }
    }

    private SigningKey signingKey(String keyId) throws ParseException, JOSEException {
        if (keyId == null || keyId.isBlank()) return null;
        SigningKeys keys = currentKeys();
        SigningKey key = keys.byId().get(keyId);
        if (key != null) return key;
        synchronized (this) {
            if (Instant.now().isBefore(nextUnknownKeyRefresh)) return null;
            nextUnknownKeyRefresh = Instant.now().plusSeconds(30);
            cachedKeys = fetchKeys();
            return cachedKeys.byId().get(keyId);
        }
    }

    private SigningKeys currentKeys() throws ParseException, JOSEException {
        SigningKeys keys = cachedKeys;
        if (keys != null && Instant.now().isBefore(keys.expiresAt())) return keys;
        synchronized (this) {
            keys = cachedKeys;
            if (keys == null || !Instant.now().isBefore(keys.expiresAt())) {
                cachedKeys = fetchKeys();
            }
            return cachedKeys;
        }
    }

    private SigningKeys fetchKeys() throws ParseException, JOSEException {
        String body = restClient.get().uri(KEYS_URL).retrieve().body(String.class);
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("Bot Framework returned an empty signing key set");
        }

        JsonNode keySet;
        try {
            keySet = objectMapper.readTree(body);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Bot Framework returned an invalid signing key set", exception);
        }
        Map<String, SigningKey> keys = new HashMap<>();
        for (JsonNode node : keySet.path("keys")) {
            String keyId = node.path("kid").asText("");
            if (keyId.isBlank()) continue;
            JWK jwk = JWK.parse(node.toString());
            if (jwk instanceof RSAKey rsaKey) {
                boolean endorsed = false;
                for (JsonNode endorsement : node.path("endorsements")) {
                    if ("msteams".equals(endorsement.asText())) endorsed = true;
                }
                keys.put(keyId, new SigningKey(rsaKey.toRSAPublicKey(), endorsed));
            }
        }
        return new SigningKeys(Map.copyOf(keys), Instant.now().plus(KEY_CACHE_DURATION));
    }

    private ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Bot Framework activity authorization");
    }

    private record SigningKey(java.security.interfaces.RSAPublicKey publicKey, boolean teamsEndorsed) {}
    private record SigningKeys(Map<String, SigningKey> byId, Instant expiresAt) {}
}
