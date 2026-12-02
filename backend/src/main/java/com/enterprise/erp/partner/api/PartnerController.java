package com.enterprise.erp.partner.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/partners")
public class PartnerController {
    private static final Set<String> TYPES = Set.of("CUSTOMER", "VENDOR", "BOTH");
    private final JdbcTemplate jdbc;

    public PartnerController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    @PreAuthorize("hasAuthority('partner:read')")
    public PartnerPage list(HttpServletRequest request,
                            @RequestParam(required = false) String type,
                            @RequestParam(required = false) String search,
                            @RequestParam(defaultValue = "true") boolean activeOnly,
                            @RequestParam(defaultValue = "0") @Min(0) int page,
                            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        UUID tenantId = tenantId(request);
        String normalizedType = clean(type);
        if (normalizedType != null && !TYPES.contains(normalizedType.toUpperCase()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type must be CUSTOMER, VENDOR or BOTH");
        String term = clean(search);
        String pattern = term == null ? null : "%" + term.toLowerCase() + "%";
        Long total = jdbc.queryForObject("""
                SELECT count(*) FROM business_partners
                WHERE tenant_id = ?
                  AND (? IS NULL OR partner_type = ? OR partner_type = 'BOTH')
                  AND (? = FALSE OR is_active = TRUE)
                  AND (? IS NULL OR lower(partner_code) LIKE ? OR lower(partner_name) LIKE ?
                       OR lower(COALESCE(email,'')) LIKE ? OR lower(COALESCE(tax_identifier,'')) LIKE ?)
                """, Long.class, tenantId,
                normalizedType == null ? null : normalizedType.toUpperCase(),
                normalizedType == null ? null : normalizedType.toUpperCase(), activeOnly,
                pattern, pattern, pattern, pattern, pattern);
        List<PartnerView> rows = jdbc.query("""
                SELECT id, company_id, partner_code, partner_type, partner_name, display_name,
                       contact_person, email, phone, tax_identifier, billing_address, shipping_address,
                       payment_terms_days, currency_code, is_active, created_at, updated_at
                FROM business_partners
                WHERE tenant_id = ?
                  AND (? IS NULL OR partner_type = ? OR partner_type = 'BOTH')
                  AND (? = FALSE OR is_active = TRUE)
                  AND (? IS NULL OR lower(partner_code) LIKE ? OR lower(partner_name) LIKE ?
                       OR lower(COALESCE(email,'')) LIKE ? OR lower(COALESCE(tax_identifier,'')) LIKE ?)
                ORDER BY partner_name, partner_code LIMIT ? OFFSET ?
                """, (rs, row) -> map(rs), tenantId,
                normalizedType == null ? null : normalizedType.toUpperCase(),
                normalizedType == null ? null : normalizedType.toUpperCase(), activeOnly,
                pattern, pattern, pattern, pattern, pattern, size, (long) page * size);
        return new PartnerPage(rows, total == null ? 0 : total, page, size);
    }

    @GetMapping("/{partnerId}")
    @PreAuthorize("hasAuthority('partner:read')")
    public PartnerView get(HttpServletRequest request, @PathVariable UUID partnerId) {
        return find(tenantId(request), partnerId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('partner:manage')")
    @Transactional
    public PartnerView create(HttpServletRequest request, @Valid @RequestBody PartnerRequest body) {
        UUID tenantId = tenantId(request);
        String type = body.type().toUpperCase();
        if (!TYPES.contains(type))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type must be CUSTOMER, VENDOR or BOTH");
        if (body.companyId() != null) requireCompany(tenantId, body.companyId());
        try {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO business_partners(tenant_id, company_id, partner_code, partner_type,
                        partner_name, display_name, contact_person, email, phone, tax_identifier,
                        billing_address, shipping_address, payment_terms_days, currency_code)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, body.companyId(), body.code().trim().toUpperCase(), type,
                    body.name().trim(), clean(body.displayName()), clean(body.contactPerson()),
                    clean(body.email()), clean(body.phone()), clean(body.taxIdentifier()),
                    clean(body.billingAddress()), clean(body.shippingAddress()), body.paymentTermsDays(),
                    body.currencyCode().toUpperCase());
            return find(tenantId, id);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Partner code already exists in this tenant");
        }
    }

    @PutMapping("/{partnerId}")
    @PreAuthorize("hasAuthority('partner:manage')")
    @Transactional
    public PartnerView update(HttpServletRequest request, @PathVariable UUID partnerId,
                              @Valid @RequestBody PartnerRequest body) {
        UUID tenantId = tenantId(request);
        String type = body.type().toUpperCase();
        if (!TYPES.contains(type))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type must be CUSTOMER, VENDOR or BOTH");
        if (body.companyId() != null) requireCompany(tenantId, body.companyId());
        try {
            int changed = jdbc.update("""
                    UPDATE business_partners SET company_id = ?, partner_code = ?, partner_type = ?,
                        partner_name = ?, display_name = ?, contact_person = ?, email = ?, phone = ?,
                        tax_identifier = ?, billing_address = ?, shipping_address = ?,
                        payment_terms_days = ?, currency_code = ?, updated_at = NOW()
                    WHERE tenant_id = ? AND id = ?
                    """, body.companyId(), body.code().trim().toUpperCase(), type, body.name().trim(),
                    clean(body.displayName()), clean(body.contactPerson()), clean(body.email()),
                    clean(body.phone()), clean(body.taxIdentifier()), clean(body.billingAddress()),
                    clean(body.shippingAddress()), body.paymentTermsDays(), body.currencyCode().toUpperCase(),
                    tenantId, partnerId);
            if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Partner not found");
            return find(tenantId, partnerId);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Partner code already exists in this tenant");
        }
    }

    @PatchMapping("/{partnerId}/status")
    @PreAuthorize("hasAuthority('partner:manage')")
    @Transactional
    public PartnerView status(HttpServletRequest request, @PathVariable UUID partnerId,
                              @Valid @RequestBody StatusRequest body) {
        UUID tenantId = tenantId(request);
        int changed = jdbc.update("""
                UPDATE business_partners SET is_active = ?, updated_at = NOW()
                WHERE tenant_id = ? AND id = ?
                """, body.active(), tenantId, partnerId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Partner not found");
        return find(tenantId, partnerId);
    }

    private void requireCompany(UUID tenantId, UUID companyId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM companies WHERE tenant_id = ? AND id = ?",
                Integer.class, tenantId, companyId);
        if (count == null || count == 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Company does not belong to this tenant");
    }

    private PartnerView find(UUID tenantId, UUID id) {
        List<PartnerView> rows = jdbc.query("""
                SELECT id, company_id, partner_code, partner_type, partner_name, display_name,
                       contact_person, email, phone, tax_identifier, billing_address, shipping_address,
                       payment_terms_days, currency_code, is_active, created_at, updated_at
                FROM business_partners WHERE tenant_id = ? AND id = ?
                """, (rs, row) -> map(rs), tenantId, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Partner not found");
        return rows.get(0);
    }

    private static PartnerView map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PartnerView(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                rs.getString("partner_code"), rs.getString("partner_type"), rs.getString("partner_name"),
                rs.getString("display_name"), rs.getString("contact_person"), rs.getString("email"),
                rs.getString("phone"), rs.getString("tax_identifier"), rs.getString("billing_address"),
                rs.getString("shipping_address"), rs.getInt("payment_terms_days"), rs.getString("currency_code"),
                rs.getBoolean("is_active"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing"); }
    }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    public record PartnerRequest(@NotBlank @Size(max=40) String code,
                                 @NotBlank @Size(max=180) String name,
                                 @NotBlank String type, UUID companyId,
                                 @Size(max=180) String displayName,
                                 @Size(max=160) String contactPerson,
                                 @Email @Size(max=254) String email,
                                 @Size(max=30) String phone,
                                 @Size(max=40) String taxIdentifier,
                                 String billingAddress, String shippingAddress,
                                 @Min(0) @Max(365) int paymentTermsDays,
                                 @NotBlank @Pattern(regexp="[A-Za-z]{3}") String currencyCode) {}
    public record StatusRequest(boolean active) {}
    public record PartnerView(UUID id, UUID companyId, String code, String type, String name,
                              String displayName, String contactPerson, String email, String phone,
                              String taxIdentifier, String billingAddress, String shippingAddress,
                              int paymentTermsDays, String currencyCode, boolean active,
                              Instant createdAt, Instant updatedAt) {}
    public record PartnerPage(List<PartnerView> items, long total, int page, int size) {}
}
