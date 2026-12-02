package com.enterprise.erp.identity.service;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Creates a local-only tenant administrator when explicitly enabled.
 * Keep ERP_BOOTSTRAP_ENABLED=false outside isolated development environments.
 */
@Component
@ConditionalOnProperty(name = "app.bootstrap.enabled", havingValue = "true")
public class DevelopmentAdminBootstrap implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final String tenantName;
    private final String tenantSlug;
    private final String adminName;
    private final String adminEmail;
    private final String adminPassword;

    public DevelopmentAdminBootstrap(
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder,
            @Value("${app.bootstrap.tenant-name:Demo Organization}") String tenantName,
            @Value("${app.bootstrap.tenant-slug:demo}") String tenantSlug,
            @Value("${app.bootstrap.admin-name:Demo Administrator}") String adminName,
            @Value("${app.bootstrap.admin-email:}") String adminEmail,
            @Value("${app.bootstrap.admin-password:}") String adminPassword) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.tenantName = tenantName;
        this.tenantSlug = tenantSlug;
        this.adminName = adminName;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (adminEmail.isBlank() || adminPassword.length() < 12) {
            throw new IllegalStateException(
                    "Bootstrap requires ERP_BOOTSTRAP_ADMIN_EMAIL and an admin password of at least 12 characters");
        }

        UUID tenantId = jdbc.queryForObject("""
                INSERT INTO tenants(name, slug, status) VALUES (?, ?, 'ACTIVE')
                ON CONFLICT (slug) DO UPDATE SET name = EXCLUDED.name
                RETURNING id
                """, UUID.class, tenantName, tenantSlug);

        List<UUID> existingUsers = jdbc.query(
                "SELECT id FROM users WHERE lower(email) = lower(?)",
                (rs, row) -> rs.getObject(1, UUID.class), adminEmail.trim());
        UUID userId;
        if (existingUsers.isEmpty()) {
            userId = jdbc.queryForObject("""
                    INSERT INTO users(email, password_hash, full_name, status)
                    VALUES (lower(?), ?, ?, 'ACTIVE') RETURNING id
                    """, UUID.class, adminEmail.trim(), passwordEncoder.encode(adminPassword), adminName);
        } else {
            userId = existingUsers.get(0);
        }

        UUID membershipId = jdbc.queryForObject("""
                INSERT INTO tenant_memberships(tenant_id, user_id, membership_status)
                VALUES (?, ?, 'ACTIVE')
                ON CONFLICT (tenant_id, user_id)
                DO UPDATE SET membership_status = 'ACTIVE'
                RETURNING id
                """, UUID.class, tenantId, userId);

        UUID roleId = jdbc.queryForObject("""
                INSERT INTO roles(tenant_id, name, description)
                VALUES (?, 'TENANT_ADMIN', 'Development tenant administrator')
                ON CONFLICT (tenant_id, name)
                DO UPDATE SET description = EXCLUDED.description
                RETURNING id
                """, UUID.class, tenantId);

        jdbc.update("""
                INSERT INTO user_roles(tenant_id, membership_id, role_id)
                VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                """, tenantId, membershipId, roleId);
    }
}
