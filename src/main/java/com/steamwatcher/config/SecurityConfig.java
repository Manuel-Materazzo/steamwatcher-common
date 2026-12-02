package com.steamwatcher.config;

import com.steamwatcher.utils.UserUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(
        securedEnabled = true,
        jsr250Enabled = true)
public class SecurityConfig {
    private static final String[] WHITELIST = {
            "/payment/paypal/captureorder/**",
            "/payment/coinbase/captureorder"
    };

    private static final Duration HTTP_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration HTTP_READ_TIMEOUT = Duration.ofSeconds(5);

    @Value("${steamwatcher.zitadel.issuer-uri:}")
    private String issuerUri;

    @Value("${steamwatcher.zitadel.jwk-set-uri:}")
    private String jwkSetUri;

    @Value("${steamwatcher.zitadel.audience:}")
    private String audience;

    @Value("${steamwatcher.zitadel.m2m-role:M2M}")
    private String m2mRole;

    @Value("${steamwatcher.zitadel.require-legacy-sub:true}")
    private boolean requireLegacySub;

    /**
     * Comma-separated list of allowed CORS origins (no trailing slashes).
     * Override with {@code steamwatcher.cors.allowed-origins} to drop localhost in production.
     */
    @Value("${steamwatcher.cors.allowed-origins:http://localhost:4200,https://steamwatcher.com,https://www.steamwatcher.com,https://beta.steamwatcher.com,https://csgo.steamwatcher.com,https://cs2.steamwatcher.com}")
    private String allowedOrigins;

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .httpBasic(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling ->
                        handling.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(WHITELIST).permitAll()
                        .anyRequest().authenticated()
                )
                .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt ->
                        jwt.jwtAuthenticationConverter(jwtAuthenticationConverter(audience))))
                .build();
    }

    @Bean
    public JwtDecoder jwtDecoder() {
        if (isBlank(issuerUri) || isBlank(jwkSetUri) || isBlank(audience)) {
            throw new IllegalStateException(
                    "steamwatcher.zitadel.issuer-uri, jwk-set-uri, and audience must be configured");
        }

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_READ_TIMEOUT);
        RestTemplate restTemplate = new RestTemplate(requestFactory);

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .restOperations(restTemplate)
                .build();
        decoder.setJwtValidator(jwtValidator(issuerUri, audience, m2mRole, requireLegacySub));
        return decoder;
    }

    protected OAuth2TokenValidator<Jwt> jwtValidator(
            String expectedIssuer,
            String expectedAudience,
            String expectedM2mRole,
            boolean enforceLegacySub) {
        if (isBlank(expectedIssuer) || isBlank(expectedAudience)) {
            throw new IllegalStateException("expectedIssuer and expectedAudience must be non-blank");
        }
        OAuth2TokenValidator<Jwt> defaultValidator = JwtValidators.createDefaultWithIssuer(expectedIssuer);

        OAuth2TokenValidator<Jwt> audienceValidator = token -> {
            List<String> aud = token.getAudience();
            if (aud != null && aud.contains(expectedAudience)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(new OAuth2Error(
                    "invalid_token",
                    "Token audience does not contain expected ZITADEL project ID",
                    null
            ));
        };

        OAuth2TokenValidator<Jwt> legacySubValidator = token -> {
            if (!enforceLegacySub || UserUtils.hasZitadelRole(token, expectedM2mRole, expectedAudience)) {
                return OAuth2TokenValidatorResult.success();
            }
            Object legacySub = token.getClaims().get(UserUtils.LEGACY_SUB_CLAIM);
            if (legacySub instanceof String str && !str.isBlank()) {
                return OAuth2TokenValidatorResult.success();
            }
            log.warn("Rejecting human JWT (sub={}) without required {} claim", token.getSubject(), UserUtils.LEGACY_SUB_CLAIM);
            return OAuth2TokenValidatorResult.failure(new OAuth2Error(
                    "invalid_token",
                    "User token is missing required legacy_sub claim",
                    null
            ));
        };

        return new DelegatingOAuth2TokenValidator<>(defaultValidator, audienceValidator, legacySubValidator);
    }

    protected Converter<Jwt, AbstractAuthenticationToken> jwtAuthenticationConverter() {
        return jwtAuthenticationConverter(audience);
    }

    protected Converter<Jwt, AbstractAuthenticationToken> jwtAuthenticationConverter(String expectedProjectId) {
        JwtGrantedAuthoritiesConverter defaultConverter = new JwtGrantedAuthoritiesConverter();

        return jwt -> {
            Set<GrantedAuthority> authorities = new HashSet<>(defaultConverter.convert(jwt));
            if (!isBlank(expectedProjectId)) {
                addRolesFromClaim(jwt.getClaimAsMap("urn:zitadel:iam:org:project:" + expectedProjectId + ":roles"), authorities);
            }
            addRolesFromClaim(jwt.getClaimAsMap("urn:zitadel:iam:org:project:roles"), authorities);
            return new JwtAuthenticationToken(jwt, authorities);
        };
    }

    private static void addRolesFromClaim(Map<String, Object> rolesMap, Set<GrantedAuthority> authorities) {
        if (rolesMap == null) {
            return;
        }
        for (String role : rolesMap.keySet()) {
            if (role != null && !role.isBlank()) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
            }
        }
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(o -> !o.isEmpty())
                .map(o -> o.endsWith("/") ? o.substring(0, o.length() - 1) : o)
                .toList());
        configuration.setAllowedMethods(Arrays.asList("PATCH", "DELETE", "GET", "POST", "OPTIONS", "PUT"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
