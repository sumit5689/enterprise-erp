package com.enterprise.erp.payment.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {
    private final JdbcTemplate jdbc;
    public PaymentController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    @PreAuthorize("hasAuthority('payment:read')")
    public PaymentPage list(HttpServletRequest request,
                            @RequestParam(required = false) String type,
                            @RequestParam(required = false) String status,
                            @RequestParam(defaultValue = "0") int page,
                            @RequestParam(defaultValue = "20") int size) {
        UUID tenant = tenantId(request);
        String t = normalize(type, Set.of("RECEIPT", "PAYMENT"), "payment type");
        String s = normalize(status, Set.of("DRAFT", "POSTED", "VOID"), "payment status");
        int p = Math.max(0, page), n = Math.min(100, Math.max(1, size));
        Long total = jdbc.queryForObject("""
            SELECT count(*) FROM payments WHERE tenant_id = ?
              AND (? IS NULL OR payment_type = ?) AND (? IS NULL OR status = ?)
            """, Long.class, tenant, t, t, s, s);
        List<PaymentView> items = jdbc.query("""
            SELECT id, payment_type, payment_number, partner_id, fiscal_period_id, payment_date,
                   currency_code, amount, method, reference, status, journal_entry_id, notes,
                   created_by, posted_by, posted_at, created_at
            FROM payments WHERE tenant_id = ?
              AND (? IS NULL OR payment_type = ?) AND (? IS NULL OR status = ?)
            ORDER BY payment_date DESC, created_at DESC LIMIT ? OFFSET ?
            """, (rs, row) -> map(rs), tenant, t, t, s, s, n, (long) p * n);
        return new PaymentPage(items, total == null ? 0 : total, p, n);
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize("hasAuthority('payment:read')")
    public PaymentView get(HttpServletRequest request, @PathVariable UUID paymentId) {
        return find(tenantId(request), paymentId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('payment:manage')")
    @Transactional
    public PaymentView create(HttpServletRequest request, @Valid @RequestBody PaymentRequest body) {
        UUID tenant = tenantId(request);
        String type = normalizeRequired(body.type(), Set.of("RECEIPT", "PAYMENT"), "payment type");
        String method = normalizeRequired(body.method(),
                Set.of("CASH", "BANK_TRANSFER", "CHEQUE", "CARD", "UPI", "OTHER"), "payment method");
        if (body.paymentDate() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment date is required");
        Period period = period(tenant, body.fiscalPeriodId());
        if (!"OPEN".equals(period.status()) || body.paymentDate().isBefore(period.start())
                || body.paymentDate().isAfter(period.end()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment date must be inside an open fiscal period");
        String expectedPartnerType = type.equals("RECEIPT") ? "CUSTOMER" : "VENDOR";
        String partnerType = jdbc.query("""
            SELECT partner_type FROM business_partners
            WHERE tenant_id = ? AND id = ? AND is_active = TRUE
            """, (rs, row) -> rs.getString(1), tenant, body.partnerId()).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Active customer/vendor not found"));
        if (!partnerType.equals(expectedPartnerType) && !partnerType.equals("BOTH"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Partner type does not match payment type");
        if (body.allocations().isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At least one invoice allocation is required");
        BigDecimal total = BigDecimal.ZERO;
        Set<UUID> invoiceIds = new java.util.HashSet<>();
        List<AllocationInput> allocations = new ArrayList<>();
        for (AllocationRequest a : body.allocations()) {
            if (!invoiceIds.add(a.invoiceId()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate invoice allocation");
            if (a.amount() == null || a.amount().signum() <= 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Allocation amount must be positive");
            Invoice invoice = invoice(tenant, a.invoiceId(), true);
            validateInvoice(invoice, type, body.partnerId(), body.currencyCode());
            allocations.add(new AllocationInput(a.invoiceId(), a.amount()));
            total = total.add(a.amount());
        }
        if (total.compareTo(body.amount()) != 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Allocation total must equal payment amount");
        UUID id;
        try {
            id = jdbc.queryForObject("""
                INSERT INTO payments(tenant_id, payment_type, payment_number, partner_id, fiscal_period_id,
                    payment_date, currency_code, amount, method, reference, notes, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, tenant, type, body.paymentNumber().trim().toUpperCase(), body.partnerId(),
                body.fiscalPeriodId(), body.paymentDate(), body.currencyCode().toUpperCase(),
                body.amount(), method, clean(body.reference()), clean(body.notes()), actor(request));
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment number already exists for this type");
        }
        for (AllocationInput a : allocations) {
            jdbc.update("""
                INSERT INTO payment_allocations(tenant_id, payment_id, invoice_id, allocated_amount)
                VALUES (?, ?, ?, ?)
                """, tenant, id, a.invoiceId(), a.amount());
        }
        return find(tenant, id);
    }

    @PostMapping("/{paymentId}/post")
    @PreAuthorize("hasAuthority('payment:post')")
    @Transactional
    public PaymentView post(HttpServletRequest request, @PathVariable UUID paymentId,
                            @Valid @RequestBody PostingAccounts accounts) {
        UUID tenant = tenantId(request);
        List<PaymentView> locked = jdbc.query("""
            SELECT id, payment_type, payment_number, partner_id, fiscal_period_id, payment_date,
                   currency_code, amount, method, reference, status, journal_entry_id, notes,
                   created_by, posted_by, posted_at, created_at
            FROM payments WHERE tenant_id = ? AND id = ? FOR UPDATE
            """, (rs, row) -> map(rs), tenant, paymentId);
        if (locked.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        PaymentView payment = locked.get(0);
        if (!"DRAFT".equals(payment.status()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only draft payments can be posted");
        Period period = period(tenant, payment.fiscalPeriodId());
        if (!"OPEN".equals(period.status()) || payment.paymentDate().isBefore(period.start())
                || payment.paymentDate().isAfter(period.end()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fiscal period is not open");
        List<AllocationInput> allocations = jdbc.query("""
            SELECT invoice_id, allocated_amount FROM payment_allocations
            WHERE tenant_id = ? AND payment_id = ? ORDER BY invoice_id
            """, (rs, row) -> new AllocationInput(rs.getObject("invoice_id", UUID.class),
            rs.getBigDecimal("allocated_amount")), tenant, paymentId);
        if (allocations.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment has no allocations");
        BigDecimal allocated = allocations.stream().map(AllocationInput::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (allocated.compareTo(payment.amount()) != 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Allocation total no longer matches payment amount");
        List<UUID> orderedIds = allocations.stream().map(AllocationInput::invoiceId).sorted().toList();
        for (UUID invoiceId : orderedIds) {
            Invoice invoice = invoice(tenant, invoiceId, true);
            validateInvoice(invoice, payment.type(), payment.partnerId(), payment.currencyCode());
            BigDecimal alreadyPaid = paidAmount(tenant, invoiceId);
            BigDecimal outstanding = invoice.grandTotal().subtract(alreadyPaid);
            BigDecimal allocation = allocations.stream().filter(a -> a.invoiceId().equals(invoiceId))
                    .findFirst().orElseThrow().amount();
            if (allocation.compareTo(outstanding) > 0)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Allocation exceeds invoice outstanding amount: " + invoice.number());
        }
        Account bank = account(tenant, accounts.bankAccountId());
        Account party = account(tenant, accounts.partyAccountId());
        if (!bank.active() || !party.active())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Posting accounts must be active");
        if (!bank.type().equals("ASSET"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bank/cash account must be ASSET");
        if (payment.type().equals("RECEIPT") && !party.type().equals("ASSET"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Customer receivable account must be ASSET");
        if (payment.type().equals("PAYMENT") && !party.type().equals("LIABILITY"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vendor payable account must be LIABILITY");
        UUID journalId = jdbc.queryForObject("""
            INSERT INTO journal_entries(tenant_id, fiscal_period_id, journal_number, entry_date,
                description, reference, created_by)
            VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
            """, UUID.class, tenant, payment.fiscalPeriodId(),
            "AUTO-" + (payment.type().equals("RECEIPT") ? "RC-" : "VP-") + payment.number(),
            payment.paymentDate(), (payment.type().equals("RECEIPT") ? "Customer receipt " : "Vendor payment ") + payment.number(),
            payment.id().toString(), actor(request));
        int lineNo = 1;
        for (AllocationInput a : allocations) {
            BigDecimal debit = payment.type().equals("PAYMENT") ? a.amount() : BigDecimal.ZERO;
            BigDecimal credit = payment.type().equals("RECEIPT") ? a.amount() : BigDecimal.ZERO;
            jdbc.update("""
                INSERT INTO journal_lines(tenant_id, journal_entry_id, line_number, account_id, description, debit, credit)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, tenant, journalId, lineNo++, accounts.partyAccountId(),
                payment.type().equals("RECEIPT") ? "Settle customer receivable" : "Settle vendor payable", debit, credit);
        }
        BigDecimal bankDebit = payment.type().equals("RECEIPT") ? payment.amount() : BigDecimal.ZERO;
        BigDecimal bankCredit = payment.type().equals("PAYMENT") ? payment.amount() : BigDecimal.ZERO;
        jdbc.update("""
            INSERT INTO journal_lines(tenant_id, journal_entry_id, line_number, account_id, description, debit, credit)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """, tenant, journalId, lineNo, accounts.bankAccountId(),
            payment.type().equals("RECEIPT") ? "Cash/bank received" : "Cash/bank paid", bankDebit, bankCredit);
        jdbc.update("""
            UPDATE journal_entries SET status = 'POSTED', posted_by = ?, posted_at = NOW(), updated_at = NOW()
            WHERE tenant_id = ? AND id = ?
            """, actor(request), tenant, journalId);
        jdbc.update("""
            UPDATE payments SET status = 'POSTED', journal_entry_id = ?, posted_by = ?, posted_at = NOW(), updated_at = NOW()
            WHERE tenant_id = ? AND id = ? AND status = 'DRAFT'
            """, journalId, actor(request), tenant, paymentId);
        return find(tenant, paymentId);
    }

    private void validateInvoice(Invoice i, String paymentType, UUID partnerId, String currency) {
        String expected = paymentType.equals("RECEIPT") ? "SALES" : "PURCHASE";
        if (!i.status().equals("POSTED") || !i.type().equals(expected) || !i.partnerId().equals(partnerId)
                || !i.currency().equalsIgnoreCase(currency))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Allocation must reference a posted matching invoice for the same partner and currency");
    }
    private BigDecimal paidAmount(UUID tenant, UUID invoiceId) {
        return jdbc.queryForObject("""
            SELECT COALESCE(SUM(a.allocated_amount), 0)
            FROM payment_allocations a JOIN payments p
              ON p.tenant_id = a.tenant_id AND p.id = a.payment_id
            WHERE a.tenant_id = ? AND a.invoice_id = ? AND p.status = 'POSTED'
            """, BigDecimal.class, tenant, invoiceId);
    }
    private Invoice invoice(UUID tenant, UUID id, boolean lock) {
        String sql = """
            SELECT id, invoice_type, invoice_number, partner_id, currency_code, grand_total, status
            FROM invoices WHERE tenant_id = ? AND id = ?
            """ + (lock ? " FOR UPDATE" : "");
        List<Invoice> rows = jdbc.query(sql, (rs, row) -> new Invoice(rs.getObject("id", UUID.class),
                rs.getString("invoice_type"), rs.getString("invoice_number"),
                rs.getObject("partner_id", UUID.class), rs.getString("currency_code"),
                rs.getBigDecimal("grand_total"), rs.getString("status")), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invoice not found");
        return rows.get(0);
    }
    private Account account(UUID tenant, UUID id) {
        List<Account> rows = jdbc.query("""
            SELECT id, account_type, is_active FROM chart_of_accounts WHERE tenant_id = ? AND id = ?
            """, (rs, row) -> new Account(rs.getObject("id", UUID.class),
            rs.getString("account_type"), rs.getBoolean("is_active")), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Posting account not found");
        return rows.get(0);
    }
    private Period period(UUID tenant, UUID id) {
        List<Period> rows = jdbc.query("""
            SELECT id, start_date, end_date, status FROM fiscal_periods WHERE tenant_id = ? AND id = ?
            """, (rs, row) -> new Period(rs.getObject("id", UUID.class), rs.getDate("start_date").toLocalDate(),
            rs.getDate("end_date").toLocalDate(), rs.getString("status")), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fiscal period not found");
        return rows.get(0);
    }
    private PaymentView find(UUID tenant, UUID id) {
        List<PaymentView> rows = jdbc.query("""
            SELECT id, payment_type, payment_number, partner_id, fiscal_period_id, payment_date,
                   currency_code, amount, method, reference, status, journal_entry_id, notes,
                   created_by, posted_by, posted_at, created_at
            FROM payments WHERE tenant_id = ? AND id = ?
            """, (rs, row) -> map(rs), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        PaymentView h = rows.get(0);
        List<AllocationView> allocations = jdbc.query("""
            SELECT a.id, a.invoice_id, i.invoice_number, a.allocated_amount
            FROM payment_allocations a JOIN invoices i
              ON i.tenant_id = a.tenant_id AND i.id = a.invoice_id
            WHERE a.tenant_id = ? AND a.payment_id = ? ORDER BY i.invoice_number
            """, (rs, row) -> new AllocationView(rs.getObject("id", UUID.class),
            rs.getObject("invoice_id", UUID.class), rs.getString("invoice_number"),
            rs.getBigDecimal("allocated_amount")), tenant, id);
        return new PaymentView(h.id(), h.type(), h.number(), h.partnerId(), h.fiscalPeriodId(),
                h.paymentDate(), h.currencyCode(), h.amount(), h.method(), h.reference(), h.status(),
                h.journalEntryId(), h.notes(), h.createdBy(), h.postedBy(), h.postedAt(), h.createdAt(), allocations);
    }
    private static PaymentView map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PaymentView(rs.getObject("id", UUID.class), rs.getString("payment_type"),
                rs.getString("payment_number"), rs.getObject("partner_id", UUID.class),
                rs.getObject("fiscal_period_id", UUID.class), rs.getDate("payment_date").toLocalDate(),
                rs.getString("currency_code"), rs.getBigDecimal("amount"), rs.getString("method"),
                rs.getString("reference"), rs.getString("status"), rs.getObject("journal_entry_id", UUID.class),
                rs.getString("notes"), rs.getString("created_by"), rs.getString("posted_by"),
                rs.getTimestamp("posted_at") == null ? null : rs.getTimestamp("posted_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(), List.of());
    }
    private static String normalize(String v, Set<String> allowed, String label) {
        if (v == null || v.isBlank()) return null;
        return normalizeRequired(v, allowed, label);
    }
    private static String normalizeRequired(String v, Set<String> allowed, String label) {
        String s = v == null ? "" : v.trim().toUpperCase();
        if (!allowed.contains(s)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported " + label);
        return s;
    }
    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing"); }
    }
    private static String actor(HttpServletRequest request) {
        Object principal = org.springframework.security.core.context.SecurityContextHolder.getContext()
                .getAuthentication() == null ? null : org.springframework.security.core.context.SecurityContextHolder.getContext()
                .getAuthentication().getPrincipal();
        if (principal == null || "anonymousUser".equals(principal))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated user is required");
        return String.valueOf(principal);
    }
    private static String clean(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    public record PaymentRequest(@NotBlank @Size(max=50) String paymentNumber, @NotBlank String type,
        @NotNull UUID partnerId, @NotNull UUID fiscalPeriodId, @NotNull LocalDate paymentDate,
        @NotBlank @Pattern(regexp="[A-Za-z]{3}") String currencyCode,
        @NotNull @DecimalMin(value="0.0001") BigDecimal amount, @NotBlank String method,
        @Size(max=100) String reference, @Size(max=1000) String notes,
        @NotEmpty @Size(max=100) List<@Valid AllocationRequest> allocations) {}
    public record AllocationRequest(@NotNull UUID invoiceId,
        @NotNull @DecimalMin(value="0.0001") BigDecimal amount) {}
    public record PostingAccounts(@NotNull UUID bankAccountId, @NotNull UUID partyAccountId) {}
    public record PaymentPage(List<PaymentView> items, long total, int page, int size) {}
    public record PaymentView(UUID id, String type, String number, UUID partnerId, UUID fiscalPeriodId,
        LocalDate paymentDate, String currencyCode, BigDecimal amount, String method, String reference,
        String status, UUID journalEntryId, String notes, String createdBy, String postedBy,
        Instant postedAt, Instant createdAt, List<AllocationView> allocations) {}
    public record AllocationView(UUID id, UUID invoiceId, String invoiceNumber, BigDecimal amount) {}
    private record AllocationInput(UUID invoiceId, BigDecimal amount) {}
    private record Invoice(UUID id, String type, String number, UUID partnerId, String currency,
        BigDecimal grandTotal, String status) {}
    private record Account(UUID id, String type, boolean active) {}
    private record Period(UUID id, LocalDate start, LocalDate end, String status) {}
}
