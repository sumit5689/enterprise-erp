package com.enterprise.erp.shared.security;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {
    private static final String SECRET = "local-test-secret-with-at-least-32-bytes-long";

    @Test
    void createsSignedTenantScopedAccessTokenWithPermissions() {
        JwtService service = new JwtService(SECRET, 15);
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID membershipId = UUID.randomUUID();

        String token = service.createAccessToken(userId, tenantId, membershipId, "Test Admin",
                List.of("TENANT_ADMIN"), List.of("rbac:manage", "company:read"));

        Claims claims = service.parseAndValidate(token);
        assertEquals(userId.toString(), claims.getSubject());
        assertEquals(tenantId.toString(), claims.get("tenantId"));
        assertEquals(membershipId.toString(), claims.get("membershipId"));
        assertEquals("Test Admin", claims.get("name"));
        assertEquals(List.of("TENANT_ADMIN"), claims.get("roles"));
        assertEquals(List.of("rbac:manage", "company:read"), claims.get("permissions"));
        assertFalse(service.isExpired(claims));
        assertEquals(900, service.accessTokenLifetimeSeconds());
    }

    @Test
    void rejectsSigningSecretsShorterThanThirtyTwoBytes() {
        assertThrows(IllegalArgumentException.class, () -> new JwtService("too-short", 15));
    }
}
