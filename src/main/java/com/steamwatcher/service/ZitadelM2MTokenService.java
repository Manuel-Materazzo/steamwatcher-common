package com.steamwatcher.service;

import okhttp3.Credentials;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * Fetches and caches ZITADEL M2M access tokens using the OAuth2 client_credentials grant.
 */
@Service
@Scope("singleton")
public class ZitadelM2MTokenService {

    private static final long EXPIRY_BUFFER_SECONDS = 60L;
    private static final long DEFAULT_EXPIRES_IN_SECONDS = 300L;
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private static final OkHttpClient CLIENT = new OkHttpClient().newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build();

    @Value("${steamwatcher.zitadel.m2m.token-uri:}")
    private String tokenUri;

    @Value("${steamwatcher.zitadel.m2m.client-id:}")
    private String clientId;

    @Value("${steamwatcher.zitadel.m2m.client-secret:}")
    private String clientSecret;

    @Value("${steamwatcher.zitadel.m2m.scope:}")
    private String scope;

    private final Object tokenLock = new Object();
    private volatile String cachedToken;
    private volatile Instant expiresAt = Instant.EPOCH;

    public ZitadelM2MTokenService() {
    }

    ZitadelM2MTokenService(String tokenUri, String clientId, String clientSecret, String scope) {
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.scope = scope;
    }

    /**
     * Returns a valid M2M bearer token, refreshing via client_credentials when absent or near expiry.
     */
    public String getToken() throws IOException {
        Instant now = Instant.now();
        String token = cachedToken;
        if (token != null && now.plusSeconds(EXPIRY_BUFFER_SECONDS).isBefore(expiresAt)) {
            return token;
        }

        synchronized (tokenLock) {
            now = Instant.now();
            if (cachedToken != null && now.plusSeconds(EXPIRY_BUFFER_SECONDS).isBefore(expiresAt)) {
                return cachedToken;
            }

            if (isBlank(tokenUri) || isBlank(clientId) || isBlank(clientSecret)) {
                throw new IOException("ZITADEL M2M credentials not configured");
            }

            FormBody.Builder form = new FormBody.Builder()
                    .add("grant_type", "client_credentials");
            if (!isBlank(scope)) {
                form.add("scope", scope);
            }

            Request request = new Request.Builder()
                    .url(tokenUri)
                    .header("Authorization", Credentials.basic(clientId, clientSecret))
                    .post(form.build())
                    .build();

            try (Response response = CLIENT.newCall(request).execute()) {
                ResponseBody body = response.body();
                String raw = body != null ? body.string() : "";
                if (!response.isSuccessful()) {
                    throw new IOException("ZITADEL M2M token request failed with HTTP " + response.code() + ": " + raw);
                }
                JsonNode json = MAPPER.readTree(raw);
                String accessToken = json.path("access_token").asString(null);
                if (isBlank(accessToken)) {
                    throw new IOException("ZITADEL M2M token response missing access_token");
                }
                long expiresIn = json.path("expires_in").asLong(DEFAULT_EXPIRES_IN_SECONDS);
                if (expiresIn <= 0) {
                    expiresIn = DEFAULT_EXPIRES_IN_SECONDS;
                }
                cachedToken = accessToken;
                expiresAt = Instant.now().plusSeconds(expiresIn);
                return cachedToken;
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
