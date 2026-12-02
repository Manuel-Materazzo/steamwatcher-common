package com.steamwatcher.utils;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Map;

public class UserUtils {

    public static final String LEGACY_SUB_CLAIM = "legacy_sub";
    public static final String DEFAULT_M2M_ROLE = "M2M";
    private static final String ZITADEL_PROJECT_ROLES_PREFIX = "urn:zitadel:iam:org:project:";
    private static final String ZITADEL_PROJECT_ROLES_SUFFIX = ":roles";
    private static final String ZITADEL_ROLES_CLAIM = "urn:zitadel:iam:org:project:roles";

    private UserUtils() {
    }

    /**
     * Resolves the SteamWatcher user identifier (Google ID) from an authenticated JWT.
     * Prefers the ZITADEL {@code legacy_sub} claim so existing users map to their legacy data,
     * falling back to {@code sub} when {@code legacy_sub} is absent.
     */
    public static String getGoogleIdFromToken(JwtAuthenticationToken authToken) {
        if (authToken == null) {
            return null;
        }
        Map<String, Object> attrs = authToken.getTokenAttributes();
        if (attrs != null) {
            Object legacySub = attrs.get(LEGACY_SUB_CLAIM);
            if (legacySub instanceof String str && !str.isBlank()) {
                return str.trim();
            }
            Object sub = attrs.get("sub");
            if (sub instanceof String str && !str.isBlank()) {
                return str.trim();
            }
        }
        return authToken.getName();
    }

    public static boolean isM2M(JwtAuthenticationToken authToken) {
        return isM2M(authToken, DEFAULT_M2M_ROLE);
    }

    public static boolean isM2M(JwtAuthenticationToken authToken, String m2mRole) {
        if (authToken == null || m2mRole == null || m2mRole.isBlank()) {
            return false;
        }
        String expectedAuthority = "ROLE_" + m2mRole;
        for (GrantedAuthority authority : authToken.getAuthorities()) {
            if (expectedAuthority.equals(authority.getAuthority())) {
                return true;
            }
        }
        return hasZitadelRole(authToken.getToken(), m2mRole, null);
    }

    public static boolean hasZitadelRole(Jwt jwt, String role, String projectId) {
        if (jwt == null || role == null || role.isBlank()) {
            return false;
        }
        if (projectId != null && !projectId.isBlank()) {
            return containsRole(jwt.getClaimAsMap(ZITADEL_PROJECT_ROLES_PREFIX + projectId + ZITADEL_PROJECT_ROLES_SUFFIX), role)
                    || containsRole(jwt.getClaimAsMap(ZITADEL_ROLES_CLAIM), role);
        }
        if (containsRole(jwt.getClaimAsMap(ZITADEL_ROLES_CLAIM), role)) {
            return true;
        }
        Map<String, Object> claims = jwt.getClaims();
        if (claims != null) {
            for (Map.Entry<String, Object> entry : claims.entrySet()) {
                String key = entry.getKey();
                if (key.startsWith(ZITADEL_PROJECT_ROLES_PREFIX)
                        && key.endsWith(ZITADEL_PROJECT_ROLES_SUFFIX)
                        && entry.getValue() instanceof Map<?, ?> rolesMap
                        && rolesMap.containsKey(role)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsRole(Map<String, Object> rolesMap, String role) {
        return rolesMap != null && rolesMap.containsKey(role);
    }
}
