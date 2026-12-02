package com.enterprise.erp.organization.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/branches")
public class BranchController {
    private final JdbcTemplate jdbc;
    public BranchController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    @PreAuthorize("hasAuthority('branch:read')")
    public List<BranchView> list(HttpServletRequest request,
                                 @RequestParam(required = false) UUID companyId) {
        UUID tenantId = tenantId(request);
        if (companyId == null) {
            return jdbc.query("""
                    SELECT b.id, b.company_id, c.name AS company_name, b.name, b.code, b.created_at
                    FROM branches b JOIN companies c
                      ON c.tenant_id = b.tenant_id AND c.id = b.company_id
                    WHERE b.tenant_id = ?
                    ORDER BY c.name, b.name
                    """, this::mapBranch, tenantId);
        }
        return jdbc.query("""
                SELECT b.id, b.company_id, c.name AS company_name, b.name, b.code, b.created_at
                FROM branches b JOIN companies c
                  ON c.tenant_id = b.tenant_id AND c.id = b.company_id
                WHERE b.tenant_id = ? AND b.company_id = ?
                ORDER BY c.name, b.name
                """, this::mapBranch, tenantId, companyId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('branch:manage')")
    @Transactional
    public BranchView create(HttpServletRequest request, @Valid @RequestBody BranchRequest body) {
        UUID tenantId = tenantId(request);
        ensureCompany(tenantId, body.companyId());
        UUID id;
        try {
            id = jdbc.queryForObject("""
                    INSERT INTO branches(tenant_id, company_id, name, code)
                    VALUES (?, ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, body.companyId(), body.name().trim(), body.code().trim().toUpperCase());
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Branch code already exists in this tenant");
        }
        return findOne(tenantId, id);
    }

    @PatchMapping("/{branchId}")
    @PreAuthorize("hasAuthority('branch:manage')")
    @Transactional
    public BranchView update(HttpServletRequest request, @PathVariable UUID branchId,
                             @Valid @RequestBody BranchRequest body) {
        UUID tenantId = tenantId(request);
        ensureCompany(tenantId, body.companyId());
        try {
            int count = jdbc.update("""
                    UPDATE branches SET company_id = ?, name = ?, code = ?
                    WHERE tenant_id = ? AND id = ?
                    """, body.companyId(), body.name().trim(), body.code().trim().toUpperCase(),
                    tenantId, branchId);
            if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found");
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Branch code already exists in this tenant");
        }
        return findOne(tenantId, branchId);
    }

    @DeleteMapping("/{branchId}")
    @PreAuthorize("hasAuthority('branch:delete')")
    @Transactional
    public void delete(HttpServletRequest request, @PathVariable UUID branchId) {
        int count = jdbc.update("DELETE FROM branches WHERE tenant_id = ? AND id = ?",
                tenantId(request), branchId);
        if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found");
    }

    private BranchView mapBranch(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new BranchView(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), rs.getString("company_name"),
                rs.getString("name"), rs.getString("code"), rs.getTimestamp("created_at").toInstant());
    }

    private void ensureCompany(UUID tenantId, UUID companyId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM companies WHERE tenant_id = ? AND id = ?",
                Integer.class, tenantId, companyId);
        if (count == null || count != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Company does not belong to the current tenant");
        }
    }

    private BranchView findOne(UUID tenantId, UUID id) {
        List<BranchView> rows = jdbc.query("""
                SELECT b.id, b.company_id, c.name AS company_name, b.name, b.code, b.created_at
                FROM branches b JOIN companies c
                  ON c.tenant_id = b.tenant_id AND c.id = b.company_id
                WHERE b.tenant_id = ? AND b.id = ?
                """, (rs, row) -> new BranchView(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), rs.getString("company_name"),
                rs.getString("name"), rs.getString("code"), rs.getTimestamp("created_at").toInstant()),
                tenantId, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found");
        return rows.get(0);
    }

    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing"); }
    }

    public record BranchRequest(@NotNull UUID companyId, @NotBlank String name, @NotBlank String code) {}
    public record BranchView(UUID id, UUID companyId, String companyName, String name, String code, Instant createdAt) {}
}
