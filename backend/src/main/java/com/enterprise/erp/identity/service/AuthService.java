package com.enterprise.erp.identity.service;

import com.enterprise.erp.shared.security.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class AuthService {
    private static final Duration REFRESH_TTL = Duration.ofDays(30);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String INVALID_LOGIN = "Invalid email, password, or tenant";
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginRateLimiter loginRateLimiter;

    public AuthService(JdbcTemplate jdbc, PasswordEncoder passwordEncoder, JwtService jwtService,
                       LoginRateLimiter loginRateLimiter) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.loginRateLimiter = loginRateLimiter;
    }

    @Transactional
    public TokenPair login(String email, String password, String tenantSlug, String clientIp) {
        if (loginRateLimiter.isBlocked(email, tenantSlug, clientIp)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many failed login attempts. Try again after 15 minutes.");
        }
        List<Account> accounts = jdbc.query("""
                SELECT u.id AS user_id, u.password_hash, u.full_name, t.id AS tenant_id,
                       tm.id AS membership_id
                FROM users u
                JOIN tenant_memberships tm ON tm.user_id = u.id
                JOIN tenants t ON t.id = tm.tenant_id
                WHERE lower(u.email) = lower(?) AND t.slug = ?
                  AND u.status = 'ACTIVE' AND tm.membership_status = 'ACTIVE'
                  AND t.status = 'ACTIVE'
                """, (rs, row) -> new Account(
                rs.getObject("user_id", UUID.class), rs.getString("password_hash"),
                rs.getString("full_name"), rs.getObject("tenant_id", UUID.class),
                rs.getObject("membership_id", UUID.class)), email.trim(), tenantSlug.trim());
        if (accounts.isEmpty() || !passwordEncoder.matches(password, accounts.get(0).passwordHash())) {
            long failures = loginRateLimiter.recordFailure(email, tenantSlug, clientIp);
            if (failures >= loginRateLimiter.maxAttempts()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                        "Too many failed login attempts. Try again after 15 minutes.");
            }
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN);
        }
        loginRateLimiter.clear(email, tenantSlug, clientIp);
        Account account = accounts.get(0);
        List<String> roles = jdbc.query("""
                SELECT r.name FROM user_roles ur
                JOIN roles r ON r.id = ur.role_id AND r.tenant_id = ur.tenant_id
                WHERE ur.tenant_id = ? AND ur.membership_id = ? ORDER BY r.name
                """, (rs, row) -> rs.getString(1), account.tenantId(), account.membershipId());
        List<String> permissions = loadPermissions(account.tenantId(), account.membershipId());
        return issuePair(account, roles, permissions);
    }

    @Transactional
    public TokenPair refresh(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token is missing");
        }
        String oldHash = hash(rawToken);
        List<RefreshSession> sessions = jdbc.query("""
                SELECT rt.user_id, rt.tenant_id, rt.membership_id, u.full_name
                FROM refresh_tokens rt
                JOIN users u ON u.id = rt.user_id
                JOIN tenants t ON t.id = rt.tenant_id
                JOIN tenant_memberships tm ON tm.id = rt.membership_id AND tm.tenant_id = rt.tenant_id
                WHERE rt.token_hash = ? AND rt.revoked_at IS NULL AND rt.expires_at > NOW()
                  AND u.status = 'ACTIVE' AND t.status = 'ACTIVE' AND tm.membership_status = 'ACTIVE'
                FOR UPDATE OF rt
                """, (rs, row) -> new RefreshSession(
                rs.getObject("user_id", UUID.class), rs.getObject("tenant_id", UUID.class),
                rs.getObject("membership_id", UUID.class), rs.getString("full_name")), oldHash);
        if (sessions.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token is invalid or expired");
        }
        RefreshSession session = sessions.get(0);
        List<String> roles = jdbc.query("""
                SELECT r.name FROM user_roles ur JOIN roles r
                  ON r.id = ur.role_id AND r.tenant_id = ur.tenant_id
                WHERE ur.tenant_id = ? AND ur.membership_id = ? ORDER BY r.name
                """, (rs, row) -> rs.getString(1), session.tenantId(), session.membershipId());
        List<String> permissions = loadPermissions(session.tenantId(), session.membershipId());
        TokenPair next = issuePair(new Account(session.userId(), null, session.fullName(),
                session.tenantId(), session.membershipId()), roles, permissions);
        jdbc.update("UPDATE refresh_tokens SET revoked_at = NOW(), replaced_by_hash = ? WHERE token_hash = ? AND revoked_at IS NULL",
                hash(next.refreshToken()), oldHash);
        return next;
    }

    @Transactional
    public void logout(String rawToken) {
        if (rawToken != null && !rawToken.isBlank()) {
            jdbc.update("UPDATE refresh_tokens SET revoked_at = NOW() WHERE token_hash = ? AND revoked_at IS NULL",
                    hash(rawToken));
        }
    }

    private List<String> loadPermissions(UUID tenantId, UUID membershipId) {
        return jdbc.query("""
                SELECT DISTINCT p.code
                FROM user_roles ur
                JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                JOIN permissions p ON p.id = rp.permission_id
                WHERE ur.tenant_id = ? AND ur.membership_id = ?
                ORDER BY p.code
                """, (rs, row) -> rs.getString(1), tenantId, membershipId);
    }

    private TokenPair issuePair(Account account, List<String> roles, List<String> permissions) {
        String refresh = newRefreshToken();
        Instant expiresAt = Instant.now().plus(REFRESH_TTL);
        jdbc.update("""
                INSERT INTO refresh_tokens(token_hash, user_id, tenant_id, membership_id, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, hash(refresh), account.userId(), account.tenantId(), account.membershipId(), expiresAt);
        String access = jwtService.createAccessToken(account.userId(), account.tenantId(),
                account.membershipId(), account.fullName(), roles, permissions);
        return new TokenPair(access, refresh, REFRESH_TTL.toSeconds(),
                jwtService.accessTokenLifetimeSeconds(), account.userId(), account.fullName(),
                account.tenantId(), account.membershipId(), roles, permissions);
    }

    private static String newRefreshToken() {
        byte[] bytes = new byte[64];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private record Account(UUID userId, String passwordHash, String fullName, UUID tenantId, UUID membershipId) {}
    private record RefreshSession(UUID userId, UUID tenantId, UUID membershipId, String fullName) {}

    public record AuthResponse(String accessToken, String tokenType, long expiresIn,
                               UUID userId, String fullName, UUID tenantId, UUID membershipId,
                               List<String> roles, List<String> permissions) {}
    public record TokenPair(String accessToken, String refreshToken, long refreshExpiresInSeconds,
                            long accessExpiresInSeconds, UUID userId, String fullName,
                            UUID tenantId, UUID membershipId, List<String> roles, List<String> permissions) {
        public AuthResponse authResponse() {
            return new AuthResponse(accessToken, "Bearer", accessExpiresInSeconds,
                    userId, fullName, tenantId, membershipId, roles, permissions);
        }
    }
}
