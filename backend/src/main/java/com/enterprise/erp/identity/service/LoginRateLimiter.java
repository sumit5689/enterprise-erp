package com.enterprise.erp.identity.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

@Component
public class LoginRateLimiter {
    private static final DefaultRedisScript<Long> INCREMENT_WITH_TTL = new DefaultRedisScript<>(
            "local n = redis.call('INCR', KEYS[1]); " +
            "if n == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]); end; return n",
            Long.class);

    private final StringRedisTemplate redis;
    private final int maxAttempts;
    private final long windowSeconds;

    public LoginRateLimiter(
            StringRedisTemplate redis,
            @Value("${app.auth.login-rate-limit.max-attempts:10}") int maxAttempts,
            @Value("${app.auth.login-rate-limit.window-seconds:900}") long windowSeconds) {
        if (maxAttempts < 1 || windowSeconds < 1) {
            throw new IllegalArgumentException("Login rate-limit settings must be positive");
        }
        this.redis = redis;
        this.maxAttempts = maxAttempts;
        this.windowSeconds = windowSeconds;
    }

    public boolean isBlocked(String email, String tenantSlug, String clientIp) {
        String count = redis.opsForValue().get(key(email, tenantSlug, clientIp));
        return count != null && parseCount(count) >= maxAttempts;
    }

    public long recordFailure(String email, String tenantSlug, String clientIp) {
        Long count = redis.execute(INCREMENT_WITH_TTL,
                List.of(key(email, tenantSlug, clientIp)), Long.toString(windowSeconds));
        return Objects.requireNonNullElse(count, (long) maxAttempts);
    }

    public void clear(String email, String tenantSlug, String clientIp) {
        redis.delete(key(email, tenantSlug, clientIp));
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    private String key(String email, String tenantSlug, String clientIp) {
        String material = normalize(email) + "|" + normalize(tenantSlug) + "|" +
                (clientIp == null || clientIp.isBlank() ? "unknown" : clientIp.trim());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return "erp:auth:login-failures:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static long parseCount(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return Long.MAX_VALUE;
        }
    }
}
