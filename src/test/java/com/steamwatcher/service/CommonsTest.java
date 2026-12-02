package com.steamwatcher.service;

import com.steamwatcher.config.SecurityConfig;
import com.steamwatcher.dto.enums.Severity;
import com.steamwatcher.exceptions.ErrorMessage;
import com.steamwatcher.exceptions.ExceptionHandlerAdvice;
import com.steamwatcher.exceptions.RestException;
import com.steamwatcher.utils.UserUtils;
import com.sun.net.httpserver.HttpServer;
import okhttp3.Request;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.MissingServletRequestParameterException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CommonsTest {

    private static final String ISSUER = "https://auth-beta.steamwatcher.com";
    private static final String PROJECT_ID = "31234567890";

    private final ExceptionHandlerAdvice advice = new ExceptionHandlerAdvice();

    @Test
    void genericExceptionHidesMessageAndAddsReference() {
        ResponseEntity<Object> r = advice.handleException(new RuntimeException("ORA-00942 secret table"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, r.getStatusCode());
        String msg = ((ErrorMessage) r.getBody()).getMessage();
        assertTrue(msg.startsWith("Internal server error (ref: "));
        assertFalse(msg.contains("ORA-00942"));
    }

    @Test
    void notWritableIs500() {
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
                advice.handleNotWritableException(new HttpMessageNotWritableException("x")).getStatusCode());
    }

    @Test
    void accessDeniedIs403() {
        assertEquals(HttpStatus.FORBIDDEN,
                advice.handleAccessDeniedException(new AccessDeniedException("no")).getStatusCode());
    }

    @Test
    void bindingErrorsAre400() {
        assertEquals(HttpStatus.BAD_REQUEST,
                advice.handleBadRequestException(new MissingServletRequestParameterException("p", "String")).getStatusCode());
    }

    @Test
    void sumoJsonEscapesAllFields() {
        SumoLogicService sumo = new SumoLogicService(new RestService(new ZitadelM2MTokenService()));
        sumo.microserviceName = "svc\"x";
        String json = sumo.generateJsonLog("job\"1", "wor\nker", "item \"Name\"\n", "tr\\ace\t", Severity.ERROR);
        JsonNode node = JsonMapper.builder().build().readTree(json);
        assertEquals("job\"1", node.get("job").asString());
        assertEquals("wor\nker", node.get("worker").asString());
        assertEquals("item \"Name\"\n", node.get("message").asString());
        assertEquals("tr\\ace\t", node.get("trace").asString());
        assertEquals("svc\"x", node.get("microservice").asString());
        sumo.destroy();
    }

    @Test
    void validateResponseComparesUrisByValue() throws Exception {
        RestService rest = new RestService(new ZitadelM2MTokenService());
        HttpRequest req = HttpRequest.newBuilder(new URI("http://localhost/a")).build();
        HttpResponse<String> same = new FakeResponse(req, new URI("http://localhost/a"), 200, "ok");
        assertDoesNotThrow(() -> rest.validateResponse(req, same));
        HttpResponse<String> other = new FakeResponse(req, new URI("http://localhost/b"), 200, "ok");
        assertThrows(RestException.class, () -> rest.validateResponse(req, other));
    }

    @Test
    void executeRequestIsNotSynchronized() throws Exception {
        assertFalse(Modifier.isSynchronized(RestService.class.getMethod("executeRequest", Request.class).getModifiers()));
        assertFalse(Modifier.isSynchronized(RestService.class.getMethod("executeM2MRequest", Request.class).getModifiers()));
    }

    @Test
    void userUtilsPrefersLegacySubAndFallsBackToSub() {
        Jwt withLegacy = buildJwt("zitadel-sub-1", List.of(PROJECT_ID), Map.of("legacy_sub", "google-sub-999"));
        assertEquals("google-sub-999", UserUtils.getGoogleIdFromToken(new JwtAuthenticationToken(withLegacy)));

        Jwt withoutLegacy = buildJwt("legacy-or-test-sub", List.of(PROJECT_ID), Map.of());
        assertEquals("legacy-or-test-sub", UserUtils.getGoogleIdFromToken(new JwtAuthenticationToken(withoutLegacy)));

        Jwt blankLegacy = buildJwt("fallback-sub", List.of(PROJECT_ID), Map.of("legacy_sub", "   "));
        assertEquals("fallback-sub", UserUtils.getGoogleIdFromToken(new JwtAuthenticationToken(blankLegacy)));
    }

    @Test
    void userUtilsRecognizesM2MByAuthorityOrZitadelRoleClaim() {
        Jwt plainUser = buildJwt("user-1", List.of(PROJECT_ID), Map.of("legacy_sub", "google-1"));
        assertFalse(UserUtils.isM2M(new JwtAuthenticationToken(plainUser)));

        JwtAuthenticationToken withAuthority = new JwtAuthenticationToken(
                plainUser, List.of(new SimpleGrantedAuthority("ROLE_M2M")));
        assertTrue(UserUtils.isM2M(withAuthority));

        Jwt withProjectRoleClaim = buildJwt(
                "svc-backend",
                List.of(PROJECT_ID),
                Map.of("urn:zitadel:iam:org:project:" + PROJECT_ID + ":roles", Map.of("M2M", Map.of("org", "sw"))));
        assertTrue(UserUtils.isM2M(new JwtAuthenticationToken(withProjectRoleClaim)));
    }

    @Test
    void securityConfigValidatorRequiresAudienceIssuerAndLegacySubForHumans() {
        SecurityConfig config = new SecurityConfig();
        OAuth2TokenValidator<Jwt> validator = new SecurityConfigBridge().validator(config, ISSUER, PROJECT_ID, "M2M", true);

        Jwt validUser = buildJwt("zitadel-1", List.of(PROJECT_ID), Map.of("legacy_sub", "google-1"));
        assertFalse(validator.validate(validUser).hasErrors());

        Jwt userMissingLegacySub = buildJwt("zitadel-1", List.of(PROJECT_ID), Map.of());
        assertTrue(validator.validate(userMissingLegacySub).hasErrors());

        Jwt validM2M = buildJwt(
                "svc-backend",
                List.of(PROJECT_ID),
                Map.of("urn:zitadel:iam:org:project:" + PROJECT_ID + ":roles", Map.of("M2M", Map.of())));
        assertFalse(validator.validate(validM2M).hasErrors());

        Jwt wrongAudience = buildJwt("zitadel-1", List.of("other-project"), Map.of("legacy_sub", "google-1"));
        assertTrue(validator.validate(wrongAudience).hasErrors());

        Jwt wrongIssuer = Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .issuer("https://accounts.google.com")
                .subject("zitadel-1")
                .audience(List.of(PROJECT_ID))
                .claim("legacy_sub", "google-1")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        assertTrue(validator.validate(wrongIssuer).hasErrors());
    }

    @Test
    void securityConfigConverterReturnsJwtAuthenticationTokenAndExtractsProjectRoles() {
        SecurityConfig config = new SecurityConfig();
        var converter = new SecurityConfigBridge().converter(config, PROJECT_ID);

        Jwt jwt = buildJwt(
                "svc-backend",
                List.of(PROJECT_ID),
                Map.of(
                        "urn:zitadel:iam:org:project:" + PROJECT_ID + ":roles", Map.of("M2M", Map.of()),
                        "urn:zitadel:iam:org:project:other-project:roles", Map.of("OTHER", Map.of())
                ));

        AbstractAuthenticationToken auth = converter.convert(jwt);
        assertInstanceOf(JwtAuthenticationToken.class, auth);
        assertTrue(auth.getAuthorities().stream().anyMatch(a -> "ROLE_M2M".equals(a.getAuthority())));
        assertFalse(auth.getAuthorities().stream().anyMatch(a -> "ROLE_OTHER".equals(a.getAuthority())));
    }

    @Test
    void zitadelM2MTokenServiceCachesAndRefreshesNearExpiry() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/oauth/v2/token", exchange -> {
                int count = requests.incrementAndGet();
                long expiresIn = count == 1 ? 300 : 10; // first call cached, second triggers refresh if re-requested
                String body = "{\"access_token\":\"tok-" + count + "\",\"expires_in\":" + expiresIn + "}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String tokenUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/oauth/v2/token";
            ZitadelM2MTokenService service = new ZitadelM2MTokenService(tokenUrl, "client-1", "secret-1", "openid");

            assertEquals("tok-1", service.getToken());
            assertEquals("tok-1", service.getToken());
            assertEquals(1, requests.get());

            // Short expiry (< 60s buffer) should not be cached across calls
            ZitadelM2MTokenService shortTtlService = new ZitadelM2MTokenService(tokenUrl, "client-1", "secret-1", "openid");
            assertEquals("tok-2", shortTtlService.getToken());
            assertEquals("tok-3", shortTtlService.getToken());
            assertEquals(3, requests.get());
        } finally {
            server.stop(0);
        }
    }

    private static Jwt buildJwt(String subject, List<String> audience, Map<String, Object> extraClaims) {
        Jwt.Builder builder = Jwt.withTokenValue("tok")
                .header("alg", "RS256")
                .issuer(ISSUER)
                .subject(subject)
                .audience(audience)
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300));
        extraClaims.forEach(builder::claim);
        return builder.build();
    }

    private static final class SecurityConfigBridge extends SecurityConfig {
        OAuth2TokenValidator<Jwt> validator(SecurityConfig target, String iss, String aud, String m2mRole, boolean enforce) {
            return super.jwtValidator(iss, aud, m2mRole, enforce);
        }

        org.springframework.core.convert.converter.Converter<Jwt, AbstractAuthenticationToken> converter(
                SecurityConfig target, String projectId) {
            return super.jwtAuthenticationConverter(projectId);
        }
    }

    private record FakeResponse(HttpRequest request, URI uri, int statusCode, String body)
            implements HttpResponse<String> {
        public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
        public Optional<javax.net.ssl.SSLSession> sslSession() { return Optional.empty(); }
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
