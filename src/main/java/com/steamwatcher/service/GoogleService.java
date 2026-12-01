package com.steamwatcher.service;

import com.google.auth.oauth2.IdToken;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.steamwatcher.utils.FileReaderUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

@Service
@Scope("singleton")
public class GoogleService {

    private volatile ServiceAccountCredentials credentials;
    private final Object credentialsLock = new Object();

    @Value("${steamwatcher.m2m-auth-file:}")
    public String authFilename;

    /**
     * Returns an ID token for M2M calls. Thread-safe: credential initialization and refresh are serialized.
     */
    public String getToken() throws IOException {
        synchronized (credentialsLock) {
            // if there are no credentials yet, log in
            if (credentials == null) {
                initializeCredentials();
            }

            // refresh if the login expired
            credentials.refreshIfExpired();

            // extract the id token
            String audience = "https://steamwatcher.com";
            IdToken idToken = credentials.idTokenWithAudience(audience, new ArrayList<>());

            return idToken.getTokenValue();
        }
    }

    private void initializeCredentials() throws IOException {
        // leggo il file
        InputStream in = FileReaderUtils.getInputstream(authFilename);

        // estraggo la lista di scope per gli spreadsheet
        List<String> scopes = List.of("openid", "profile", "email");
        // genero le credenziali
        credentials = (ServiceAccountCredentials) ServiceAccountCredentials.fromStream(in).createScoped(scopes);
    }
}