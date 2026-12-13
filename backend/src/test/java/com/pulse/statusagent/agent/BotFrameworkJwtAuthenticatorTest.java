package com.pulse.statusagent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BotFrameworkJwtAuthenticatorTest {
    private static final String SERVICE_URL = "https://smba.trafficmanager.net/amer/";

    @Test
    void acceptsSignedConnectorTokenWithAudienceServiceUrlAndTeamsEndorsement() throws Exception {
        TestSetup setup = setup(true);
        assertDoesNotThrow(() -> setup.authenticator().validate(
                "Bearer " + token(setup, "bot-1", SERVICE_URL), activity(SERVICE_URL)));
        setup.server().verify();
    }

    @Test
    void rejectsWrongAudienceAndServiceUrl() throws Exception {
        TestSetup setup = setup(true);
        assertThrows(ResponseStatusException.class, () -> setup.authenticator().validate(
                "Bearer " + token(setup, "other-bot", SERVICE_URL), activity(SERVICE_URL)));
        setup.server().verify();

        TestSetup mismatchedServiceUrl = setup(true);
        assertThrows(ResponseStatusException.class, () -> mismatchedServiceUrl.authenticator().validate(
                "Bearer " + token(mismatchedServiceUrl, "bot-1", "https://smba.trafficmanager.net/other/"),
                activity(SERVICE_URL)));
        mismatchedServiceUrl.server().verify();
    }

    @Test
    void rejectsSigningKeyWithoutTeamsEndorsement() throws Exception {
        TestSetup setup = setup(false);
        assertThrows(ResponseStatusException.class, () -> setup.authenticator().validate(
                "Bearer " + token(setup, "bot-1", SERVICE_URL), activity(SERVICE_URL)));
        setup.server().verify();
    }

    @Test
    void rejectsMissingAuthorizationAndUntrustedServiceUrl() throws Exception {
        TestSetup setup = setup(true);
        assertThrows(ResponseStatusException.class,
                () -> setup.authenticator().validate(null, activity(SERVICE_URL)));
        assertThrows(ResponseStatusException.class, () -> setup.authenticator().validate(
                "Bearer " + token(setup, "bot-1", SERVICE_URL),
                activity("https://127.0.0.1/internal")));
        setup.server().verify();
    }

    private TestSetup setup(boolean endorsed) throws Exception {
        var rsa = new RSAKeyGenerator(2048).keyID("signing-key").generate();
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode jwk = mapper.valueToTree(rsa.toPublicJWK().toJSONObject());
        jwk.putArray("endorsements").add(endorsed ? "msteams" : "another-channel");
        ObjectNode keySet = mapper.createObjectNode();
        keySet.putArray("keys").add(jwk);
        String jwks = keySet.toString();

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://login.botframework.com/v1/.well-known/keys"))
                .andRespond(withSuccess(jwks, APPLICATION_JSON));
        return new TestSetup(new BotFrameworkJwtAuthenticator(builder, mapper, "bot-1"), server, rsa);
    }

    private String token(TestSetup setup, String audience, String serviceUrl) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("https://api.botframework.com")
                .audience(audience)
                .notBeforeTime(Date.from(now.minusSeconds(30)))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("serviceUrl", serviceUrl)
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID("signing-key").build(), claims);
        jwt.sign(new RSASSASigner(setup.rsaKey().toPrivateKey()));
        return jwt.serialize();
    }

    private ObjectNode activity(String serviceUrl) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode activity = mapper.createObjectNode();
        activity.put("serviceUrl", serviceUrl);
        activity.put("channelId", "msteams");
        return activity;
    }

    private record TestSetup(BotFrameworkJwtAuthenticator authenticator,
                             MockRestServiceServer server,
                             com.nimbusds.jose.jwk.RSAKey rsaKey) {}
}
