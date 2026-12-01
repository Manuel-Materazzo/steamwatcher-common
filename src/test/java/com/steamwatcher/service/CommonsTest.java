package com.steamwatcher.service;

import com.steamwatcher.dto.enums.Severity;
import com.steamwatcher.exceptions.ErrorMessage;
import com.steamwatcher.exceptions.ExceptionHandlerAdvice;
import com.steamwatcher.exceptions.RestException;
import okhttp3.Request;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class CommonsTest {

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
        SumoLogicService sumo = new SumoLogicService(new RestService(new GoogleService()));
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
        RestService rest = new RestService(new GoogleService());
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

    private record FakeResponse(HttpRequest request, URI uri, int statusCode, String body)
            implements HttpResponse<String> {
        public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
        public Optional<javax.net.ssl.SSLSession> sslSession() { return Optional.empty(); }
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
