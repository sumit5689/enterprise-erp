package com.enterprise.erp.identity.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasAuthority('rbac:manage')")
public class RoleManagementController {
    private final JdbcTemplate jdbc;

    public RoleManagementController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/permissions")
    public List<PermissionView> permissions() {
        return jdbc.query("SELECT code, description FROM permissions ORDER BY code",
                (rs, row) -> new PermissionView(rs.getString("code"), rs.getString("description")));
    }

    @GetMapping("/roles")
    public List<RoleView> roles(HttpServletRequest request) {
        UUID tenantId = tenantId(request);
        return jdbc.query("""
                SELECT r.id, r.name, r.description,
                       COALESCE(array_agg(p.code) FILTER (WHERE p.code IS NOT NULL), ARRAY[]::text[]) AS permissions
                FROM roles r
                LEFT JOIN role_permissions rp ON rp.tenant_id = r.tenant_id AND rp.role_id = r.id
                LEFT JOIN permissions p ON p.id = rp.permission_id
                WHERE r.tenant_id = ?
                GROUP BY r.id, r.name, r.description
                ORDER BY r.name
                """, (rs, row) -> new RoleView(rs.getObject("id", UUID.class),
                rs.getString("name"), rs.getString("description"),
                List.of((String[]) rs.getArray("permissions").getArray())), tenantId);
    }

    @PutMapping("/roles/{roleId}/permissions")
    @Transactional
    public RoleView replacePermissions(@PathVariable UUID roleId,
                                       @Valid @RequestBody ReplacePermissionsRequest body,
                                       HttpServletRequest request) {
        UUID tenantId = tenantId(request);
        Integer roleCount = jdbc.queryForObject(
                "SELECT count(*) FROM roles WHERE tenant_id = ? AND id = ?", Integer.class, tenantId, roleId);
        if (roleCount == null || roleCount != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Role not found in current tenant");
        }
        Set<String> codes = Set.copyOf(body.permissionCodes());
        if (!codes.isEmpty()) {
            Integer found = jdbc.queryForObject(
                    "SELECT count(*) FROM permissions WHERE code = ANY (?)", Integer.class,
                    jdbc.getDataSource() == null ? null : jdbc.getDataSource().getConnection(), codes.toArray(String[]::new));
        }
        List<String> unknown = codes.stream().filter(code -> jdbc.queryForList(
                "SELECT code FROM permissions WHERE code = ?", String.class, code).isEmpty()).toList();
        if (!unknown.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown permissions: " + String.join(", ", unknown));
        }
        jdbc.update("DELETE FROM role_permissions WHERE tenant_id = ? AND role_id = ?", tenantId, roleId);
        codes.forEach(code -> jdbc.update("""
                INSERT INTO role_permissions(tenant_id, role_id, permission_id)
                SELECT ?, ?, id FROM permissions WHERE code = ?
                """, tenantId, roleId, code));
        return roles(request).stream().filter(role -> role.id().equals(roleId)).findFirst().orElseThrow();
    }

    private static UUID tenantId(HttpServletRequest request) {
        try {
            return UUID.fromString(String.valueOf(request.getAttribute("tenantId")));
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing");
        }
    }

    public record PermissionView(String code, String description) {}
    public record RoleView(UUID id, String name, String description, List<String> permissions) {}
    public record ReplacePermissionsRequest(@NotEmpty Set<String> permissionCodes) {}
}
