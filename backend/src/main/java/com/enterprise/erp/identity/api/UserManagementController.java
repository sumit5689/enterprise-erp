package com.enterprise.erp.identity.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasAuthority('user:manage')")
public class UserManagementController {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public UserManagementController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    @GetMapping
    public UserPage list(HttpServletRequest request,
                         @RequestParam(defaultValue = "0") int page,
                         @RequestParam(defaultValue = "20") int size,
                         @RequestParam(required = false) String search,
                         @RequestParam(required = false) String status) {
        UUID tenantId = tenantId(request);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        String term = search == null ? "" : search.trim();
        String state = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (state != null && !Set.of("ACTIVE", "SUSPENDED").contains(state)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported membership status");
        }
        Long total = jdbc.queryForObject("""
                SELECT count(*) FROM tenant_memberships tm
                JOIN users u ON u.id = tm.user_id
                WHERE tm.tenant_id = ?
                  AND (? = '' OR u.email ILIKE '%' || ? || '%' OR u.full_name ILIKE '%' || ? || '%')
                  AND (? IS NULL OR tm.membership_status = ?)
                """, Long.class, tenantId, term, term, term, state, state);
        List<UserItem> items = jdbc.query("""
                SELECT tm.id AS membership_id, u.id AS user_id, u.email, u.full_name,
                       tm.phone, tm.job_title, tm.department, tm.membership_status,
                       tm.created_at,
                       COALESCE(array_agg(DISTINCT r.name) FILTER (WHERE r.name IS NOT NULL), ARRAY[]::text[]) AS roles
                FROM tenant_memberships tm
                JOIN users u ON u.id = tm.user_id
                LEFT JOIN user_roles ur ON ur.tenant_id = tm.tenant_id AND ur.membership_id = tm.id
                LEFT JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
                WHERE tm.tenant_id = ?
                  AND (? = '' OR u.email ILIKE '%' || ? || '%' OR u.full_name ILIKE '%' || ? || '%')
                  AND (? IS NULL OR tm.membership_status = ?)
                GROUP BY tm.id, u.id
                ORDER BY tm.created_at DESC
                LIMIT ? OFFSET ?
                """, (rs, row) -> new UserItem(
                rs.getObject("membership_id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("email"), rs.getString("full_name"),
                rs.getString("phone"), rs.getString("job_title"), rs.getString("department"),
                rs.getString("membership_status"),
                rs.getTimestamp("created_at").toInstant(),
                List.of((String[]) rs.getArray("roles").getArray())
        ), tenantId, term, term, term, state, state, safeSize, (long) safePage * safeSize);
        return new UserPage(items, total == null ? 0 : total, safePage, safeSize);
    }

    @PostMapping
    @Transactional
    public UserItem create(HttpServletRequest request, @Valid @RequestBody CreateUserRequest body) {
        UUID tenantId = tenantId(request);
        UUID userId;
        List<UUID> existing = jdbc.query("""
                SELECT id FROM users WHERE lower(email) = lower(?)
                """, (rs, row) -> rs.getObject(1, UUID.class), body.email().trim());
        if (existing.isEmpty()) {
            userId = jdbc.queryForObject("""
                    INSERT INTO users(email, password_hash, full_name, status)
                    VALUES (?, ?, ?, 'ACTIVE') RETURNING id
                    """, UUID.class, body.email().trim().toLowerCase(),
                    passwordEncoder.encode(body.temporaryPassword()), body.fullName().trim());
        } else {
            userId = existing.get(0);
            Integer active = jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ? AND status = 'ACTIVE'",
                    Integer.class, userId);
            if (active == null || active == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This account is disabled");
            }
        }

        UUID membershipId;
        try {
            membershipId = jdbc.queryForObject("""
                    INSERT INTO tenant_memberships(tenant_id, user_id, membership_status, phone, job_title, department)
                    VALUES (?, ?, 'ACTIVE', ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, userId, body.phone(), body.jobTitle(), body.department());
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This email already belongs to the selected tenant");
        }

        assignRoles(tenantId, membershipId, body.roleIds());
        return findOne(tenantId, membershipId);
    }

    @PatchMapping("/{membershipId}")
    @Transactional
    public UserItem update(HttpServletRequest request, @PathVariable UUID membershipId,
                           @Valid @RequestBody UpdateUserRequest body) {
        UUID tenantId = tenantId(request);
        int changed = jdbc.update("""
                UPDATE tenant_memberships
                SET phone = ?, job_title = ?, department = ?, updated_at = NOW()
                WHERE tenant_id = ? AND id = ?
                """, body.phone(), body.jobTitle(), body.department(), tenantId, membershipId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User membership not found");
        if (body.roleIds() != null) assignRoles(tenantId, membershipId, body.roleIds());
        return findOne(tenantId, membershipId);
    }

    @PatchMapping("/{membershipId}/status")
    @Transactional
    public UserItem updateStatus(HttpServletRequest request, @PathVariable UUID membershipId,
                                 @Valid @RequestBody StatusRequest body) {
        UUID tenantId = tenantId(request);
        String status = body.status().trim().toUpperCase();
        if (!Set.of("ACTIVE", "SUSPENDED").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Status must be ACTIVE or SUSPENDED");
        }
        int changed = jdbc.update("""
                UPDATE tenant_memberships SET membership_status = ?, updated_at = NOW()
                WHERE tenant_id = ? AND id = ?
                """, status, tenantId, membershipId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User membership not found");
        return findOne(tenantId, membershipId);
    }

    private void assignRoles(UUID tenantId, UUID membershipId, Set<UUID> roleIds) {
        if (roleIds == null) return;
        Integer validCount = jdbc.queryForObject("""
                SELECT count(*) FROM roles WHERE tenant_id = ? AND id = ?
                """, Integer.class, tenantId, roleIds.isEmpty() ? null : roleIds.iterator().next());
        if (!roleIds.isEmpty()) {
            Integer count = jdbc.queryForObject("SELECT count(*) FROM roles WHERE tenant_id = ? AND id = ANY (?)",
                    Integer.class, tenantId, jdbc.getDataSource() == null ? null :
                            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<java.sql.Array>) connection ->
                                    connection.createArrayOf("uuid", roleIds.toArray())));
            if (count == null || count != roleIds.size()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "One or more roles do not belong to this tenant");
            }
        }
        jdbc.update("DELETE FROM user_roles WHERE tenant_id = ? AND membership_id = ?", tenantId, membershipId);
        for (UUID roleId : roleIds) {
            jdbc.update("INSERT INTO user_roles(tenant_id, membership_id, role_id) VALUES (?, ?, ?)",
                    tenantId, membershipId, roleId);
        }
    }

    private UserItem findOne(UUID tenantId, UUID membershipId) {
        List<UserItem> rows = jdbc.query("""
                SELECT tm.id AS membership_id, u.id AS user_id, u.email, u.full_name,
                       tm.phone, tm.job_title, tm.department, tm.membership_status, tm.created_at,
                       COALESCE(array_agg(DISTINCT r.name) FILTER (WHERE r.name IS NOT NULL), ARRAY[]::text[]) AS roles
                FROM tenant_memberships tm JOIN users u ON u.id = tm.user_id
                LEFT JOIN user_roles ur ON ur.tenant_id = tm.tenant_id AND ur.membership_id = tm.id
                LEFT JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
                WHERE tm.tenant_id = ? AND tm.id = ?
                GROUP BY tm.id, u.id
                """, (rs, row) -> new UserItem(
                rs.getObject("membership_id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getString("email"), rs.getString("full_name"), rs.getString("phone"),
                rs.getString("job_title"), rs.getString("department"), rs.getString("membership_status"),
                rs.getTimestamp("created_at").toInstant(), List.of((String[]) rs.getArray("roles").getArray())
        ), tenantId, membershipId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User membership not found");
        return rows.get(0);
    }

    private UUID tenantId(HttpServletRequest request) {
        Object value = request.getAttribute("tenantId");
        if (value == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing");
        return UUID.fromString(value.toString());
    }

    public record CreateUserRequest(@NotBlank @Email String email, @NotBlank String fullName,
                                    @NotBlank String temporaryPassword, String phone, String jobTitle,
                                    String department, @NotNull Set<UUID> roleIds) {}
    public record UpdateUserRequest(String phone, String jobTitle, String department, Set<UUID> roleIds) {}
    public record StatusRequest(@NotBlank String status) {}
    public record UserItem(UUID membershipId, UUID userId, String email, String fullName,
                           String phone, String jobTitle, String department, String status,
                           java.time.Instant createdAt, List<String> roles) {}
    public record UserPage(List<UserItem> items, long total, int page, int size) {}
}
