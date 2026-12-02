package com.enterprise.erp.organization.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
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
@RequestMapping("/api/v1/companies")
public class CompanyController {
    private final JdbcTemplate jdbc;
    public CompanyController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    @PreAuthorize("hasAuthority('company:read')")
    public List<CompanyView> list(HttpServletRequest request) {
        UUID tenantId = tenantId(request);
        return jdbc.query("""
                SELECT id, name, legal_name, tax_number, base_currency, created_at, updated_at
                FROM companies WHERE tenant_id = ? ORDER BY name
                """, (rs, row) -> new CompanyView(rs.getObject("id", UUID.class),
                rs.getString("name"), rs.getString("legal_name"), rs.getString("tax_number"),
                rs.getString("base_currency"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant()), tenantId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('company:manage')")
    @Transactional
    public CompanyView create(HttpServletRequest request, @Valid @RequestBody CompanyRequest body) {
        UUID tenantId = tenantId(request);
        UUID id;
        try {
            id = jdbc.queryForObject("""
                    INSERT INTO companies(tenant_id, name, legal_name, tax_number, base_currency)
                    VALUES (?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, body.name().trim(), clean(body.legalName()),
                    clean(body.taxNumber()), body.baseCurrency().toUpperCase());
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A company with this name already exists");
        }
        return findOne(tenantId, id);
    }

    @PatchMapping("/{companyId}")
    @PreAuthorize("hasAuthority('company:manage')")
    @Transactional
    public CompanyView update(HttpServletRequest request, @PathVariable UUID companyId,
                              @Valid @RequestBody CompanyRequest body) {
        UUID tenantId = tenantId(request);
        try {
            int count = jdbc.update("""
                    UPDATE companies SET name = ?, legal_name = ?, tax_number = ?,
                           base_currency = ?, updated_at = NOW()
                    WHERE tenant_id = ? AND id = ?
                    """, body.name().trim(), clean(body.legalName()), clean(body.taxNumber()),
                    body.baseCurrency().toUpperCase(), tenantId, companyId);
            if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found");
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A company with this name already exists");
        }
        return findOne(tenantId, companyId);
    }

    @DeleteMapping("/{companyId}")
    @PreAuthorize("hasAuthority('company:delete')")
    @Transactional
    public void delete(HttpServletRequest request, @PathVariable UUID companyId) {
        UUID tenantId = tenantId(request);
        Integer branches = jdbc.queryForObject(
                "SELECT count(*) FROM branches WHERE tenant_id = ? AND company_id = ?",
                Integer.class, tenantId, companyId);
        if (branches != null && branches > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Delete or reassign the company's branches before deleting it");
        }
        int count = jdbc.update("DELETE FROM companies WHERE tenant_id = ? AND id = ?", tenantId, companyId);
        if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found");
    }

    private CompanyView findOne(UUID tenantId, UUID id) {
        List<CompanyView> rows = jdbc.query("""
                SELECT id, name, legal_name, tax_number, base_currency, created_at, updated_at
                FROM companies WHERE tenant_id = ? AND id = ?
                """, (rs, row) -> new CompanyView(rs.getObject("id", UUID.class),
                rs.getString("name"), rs.getString("legal_name"), rs.getString("tax_number"),
                rs.getString("base_currency"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant()), tenantId, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found");
        return rows.get(0);
    }

    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing"); }
    }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    public record CompanyRequest(@NotBlank String name, String legalName, String taxNumber,
                                 @NotBlank @Pattern(regexp = "^[A-Za-z]{3}$") String baseCurrency) {}
    public record CompanyView(UUID id, String name, String legalName, String taxNumber,
                              String baseCurrency, Instant createdAt, Instant updatedAt) {}
}
