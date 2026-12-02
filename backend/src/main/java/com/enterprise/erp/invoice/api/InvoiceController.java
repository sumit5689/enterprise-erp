package com.enterprise.erp.invoice.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/invoices")
public class InvoiceController {
    private final JdbcTemplate jdbc;
    public InvoiceController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping
    @PreAuthorize("hasAuthority('invoice:read')")
    public InvoicePage list(HttpServletRequest request,
                            @RequestParam(required = false) String type,
                            @RequestParam(required = false) String status,
                            @RequestParam(defaultValue = "0") int page,
                            @RequestParam(defaultValue = "20") int size) {
        UUID tenant = tenantId(request);
        String t = normalize(type, Set.of("SALES", "PURCHASE"), "invoice type");
        String s = normalize(status, Set.of("DRAFT", "POSTED", "VOID"), "invoice status");
        int p = Math.max(0, page), n = Math.min(100, Math.max(1, size));
        Long total = jdbc.queryForObject("""
            SELECT count(*) FROM invoices WHERE tenant_id = ?
              AND (? IS NULL OR invoice_type = ?) AND (? IS NULL OR status = ?)
            """, Long.class, tenant, t, t, s, s);
        List<InvoiceView> items = jdbc.query("""
            SELECT id, invoice_type, invoice_number, partner_id, fiscal_period_id, invoice_date,
                   due_date, currency_code, subtotal, tax_total, grand_total, status,
                   journal_entry_id, notes, created_by, posted_by, posted_at, created_at
            FROM invoices WHERE tenant_id = ?
              AND (? IS NULL OR invoice_type = ?) AND (? IS NULL OR status = ?)
            ORDER BY invoice_date DESC, created_at DESC LIMIT ? OFFSET ?
            """, (rs, row) -> map(rs), tenant, t, t, s, s, n, (long) p * n);
        return new InvoicePage(items, total == null ? 0 : total, p, n);
    }

    @GetMapping("/{invoiceId}")
    @PreAuthorize("hasAuthority('invoice:read')")
    public InvoiceView get(HttpServletRequest request, @PathVariable UUID invoiceId) {
        return find(tenantId(request), invoiceId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('invoice:manage')")
    @Transactional
    public InvoiceView create(HttpServletRequest request, @Valid @RequestBody InvoiceRequest body) {
        UUID tenant = tenantId(request);
        String type = body.type().toUpperCase();
        if (!Set.of("SALES", "PURCHASE").contains(type))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invoice type must be SALES or PURCHASE");
        if (body.dueDate().isBefore(body.invoiceDate()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Due date cannot precede invoice date");
        String partnerType = jdbc.query("""
            SELECT partner_type FROM business_partners
            WHERE tenant_id = ? AND id = ? AND is_active = TRUE
            """, (rs, row) -> rs.getString(1), tenant, body.partnerId())
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Active partner not found"));
        if (type.equals("SALES") && !Set.of("CUSTOMER", "BOTH").contains(partnerType))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sales invoices require a customer");
        if (type.equals("PURCHASE") && !Set.of("VENDOR", "BOTH").contains(partnerType))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Purchase invoices require a vendor");
        Period period = period(tenant, body.fiscalPeriodId());
        if (!"OPEN".equals(period.status()) || body.invoiceDate().isBefore(period.start())
                || body.invoiceDate().isAfter(period.end()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invoice date must be inside an open fiscal period");
        BigDecimal subtotal = BigDecimal.ZERO, tax = BigDecimal.ZERO;
        List<CalculatedLine> lines = new ArrayList<>();
        for (int i = 0; i < body.lines().size(); i++) {
            InvoiceLineRequest line = body.lines().get(i);
            BigDecimal base = line.quantity().multiply(line.unitPrice()).setScale(4, RoundingMode.HALF_UP);
            BigDecimal taxAmount = base.multiply(line.taxRate()).divide(new BigDecimal("100"), 4, RoundingMode.HALF_UP);
            lines.add(new CalculatedLine(i + 1, line.description().trim(), line.quantity(),
                    line.unitPrice(), line.taxRate(), base, taxAmount, base.add(taxAmount)));
            subtotal = subtotal.add(base); tax = tax.add(taxAmount);
        }
        BigDecimal grand = subtotal.add(tax);
        UUID id;
        try {
            id = jdbc.queryForObject("""
                INSERT INTO invoices(tenant_id, invoice_type, invoice_number, partner_id, fiscal_period_id,
                    invoice_date, due_date, currency_code, subtotal, tax_total, grand_total, notes, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, tenant, type, body.invoiceNumber().trim().toUpperCase(), body.partnerId(),
                body.fiscalPeriodId(), body.invoiceDate(), body.dueDate(), body.currencyCode().toUpperCase(),
                subtotal, tax, grand, clean(body.notes()), actor(request));
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invoice number already exists for this type");
        }
        for (CalculatedLine line : lines) {
            jdbc.update("""
                INSERT INTO invoice_lines(tenant_id, invoice_id, line_number, description, quantity,
                    unit_price, tax_rate, line_subtotal, tax_amount, line_total)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenant, id, line.number(), line.description(), line.quantity(), line.unitPrice(),
                line.taxRate(), line.subtotal(), line.tax(), line.total());
        }
        return find(tenant, id);
    }

    @PostMapping("/{invoiceId}/post")
    @PreAuthorize("hasAuthority('invoice:post')")
    @Transactional
    public InvoiceView post(HttpServletRequest request, @PathVariable UUID invoiceId,
                            @Valid @RequestBody PostingAccounts accounts) {
        UUID tenant = tenantId(request);
        List<InvoiceView> locked = jdbc.query("""
            SELECT id, invoice_type, invoice_number, partner_id, fiscal_period_id, invoice_date,
                   due_date, currency_code, subtotal, tax_total, grand_total, status,
                   journal_entry_id, notes, created_by, posted_by, posted_at, created_at
            FROM invoices WHERE tenant_id = ? AND id = ? FOR UPDATE
            """, (rs, row) -> map(rs), tenant, invoiceId);
        if (locked.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found");
        InvoiceView invoice = locked.get(0);
        if (!"DRAFT".equals(invoice.status()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only draft invoices can be posted");
        Period period = period(tenant, invoice.fiscalPeriodId());
        if (!"OPEN".equals(period.status()) || invoice.invoiceDate().isBefore(period.start())
                || invoice.invoiceDate().isAfter(period.end()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fiscal period is not open for this invoice");
        String type = invoice.type();
        Account party = account(tenant, accounts.partyAccountId());
        Account trading = account(tenant, accounts.tradingAccountId());
        if (!party.active() || !trading.active())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Posting accounts must be active");
        if (type.equals("SALES") && (!party.type().equals("ASSET") || !trading.type().equals("REVENUE")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sales requires an ASSET receivable and REVENUE account");
        if (type.equals("PURCHASE") && (!party.type().equals("LIABILITY") || !trading.type().equals("EXPENSE")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Purchase requires a LIABILITY payable and EXPENSE account");
        BigDecimal debitParty = type.equals("SALES") ? invoice.grandTotal() : BigDecimal.ZERO;
        BigDecimal creditParty = type.equals("PURCHASE") ? invoice.grandTotal() : BigDecimal.ZERO;
        BigDecimal debitTrading = type.equals("PURCHASE") ? invoice.subtotal() : BigDecimal.ZERO;
        BigDecimal creditTrading = type.equals("SALES") ? invoice.subtotal() : BigDecimal.ZERO;
        BigDecimal taxDebit = BigDecimal.ZERO, taxCredit = BigDecimal.ZERO;
        List<JournalLine> journalLines = new ArrayList<>();
        journalLines.add(new JournalLine(accounts.partyAccountId(), type.equals("SALES") ? "Accounts receivable" : "Accounts payable",
                debitParty, creditParty));
        journalLines.add(new JournalLine(accounts.tradingAccountId(), type.equals("SALES") ? "Sales revenue" : "Purchase expense",
                debitTrading, creditTrading));
        if (invoice.taxTotal().signum() > 0) {
            if (accounts.taxAccountId() == null)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tax account is required when invoice tax is non-zero");
            Account taxAccount = account(tenant, accounts.taxAccountId());
            if (!taxAccount.active())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tax account must be active");
            if (type.equals("SALES") && !taxAccount.type().equals("LIABILITY"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sales output tax account must be LIABILITY");
            if (type.equals("PURCHASE") && !taxAccount.type().equals("ASSET"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Purchase input tax account must be ASSET");
            taxDebit = type.equals("PURCHASE") ? invoice.taxTotal() : BigDecimal.ZERO;
            taxCredit = type.equals("SALES") ? invoice.taxTotal() : BigDecimal.ZERO;
            journalLines.add(new JournalLine(accounts.taxAccountId(), "Input/output tax", taxDebit, taxCredit));
        }
        UUID journalId = jdbc.queryForObject("""
            INSERT INTO journal_entries(tenant_id, fiscal_period_id, journal_number, entry_date,
                description, reference, created_by)
            VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
            """, UUID.class, tenant, invoice.fiscalPeriodId(),
            "AUTO-" + (type.equals("SALES") ? "SI-" : "PI-") + invoice.number(),
            invoice.invoiceDate(), (type.equals("SALES") ? "Sales invoice " : "Purchase invoice ") + invoice.number(),
            invoice.id().toString(), actor(request));
        int lineNo = 1;
        for (JournalLine line : journalLines) {
            jdbc.update("""
                INSERT INTO journal_lines(tenant_id, journal_entry_id, line_number, account_id, description, debit, credit)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, tenant, journalId, lineNo++, line.accountId(), line.description(), line.debit(), line.credit());
        }
        jdbc.update("""
            UPDATE journal_entries SET status = 'POSTED', posted_by = ?, posted_at = NOW(), updated_at = NOW()
            WHERE tenant_id = ? AND id = ?
            """, actor(request), tenant, journalId);
        jdbc.update("""
            UPDATE invoices SET status = 'POSTED', journal_entry_id = ?, posted_by = ?, posted_at = NOW(), updated_at = NOW()
            WHERE tenant_id = ? AND id = ? AND status = 'DRAFT'
            """, journalId, actor(request), tenant, invoiceId);
        return find(tenant, invoiceId);
    }

    private Period period(UUID tenant, UUID id) {
        List<Period> rows = jdbc.query("""
            SELECT id, start_date, end_date, status FROM fiscal_periods WHERE tenant_id = ? AND id = ?
            """, (rs, row) -> new Period(rs.getObject("id", UUID.class), rs.getDate("start_date").toLocalDate(),
            rs.getDate("end_date").toLocalDate(), rs.getString("status")), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fiscal period not found");
        return rows.get(0);
    }
    private Account account(UUID tenant, UUID id) {
        List<Account> rows = jdbc.query("""
            SELECT id, account_type, is_active FROM chart_of_accounts WHERE tenant_id = ? AND id = ?
            """, (rs, row) -> new Account(rs.getObject("id", UUID.class), rs.getString("account_type"),
            rs.getBoolean("is_active")), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Posting account not found");
        return rows.get(0);
    }
    private InvoiceView find(UUID tenant, UUID id) {
        List<InvoiceView> rows = jdbc.query("""
            SELECT id, invoice_type, invoice_number, partner_id, fiscal_period_id, invoice_date,
                   due_date, currency_code, subtotal, tax_total, grand_total, status,
                   journal_entry_id, notes, created_by, posted_by, posted_at, created_at
            FROM invoices WHERE tenant_id = ? AND id = ?
            """, (rs, row) -> map(rs), tenant, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found");
        InvoiceView h = rows.get(0);
        List<InvoiceLineView> lines = jdbc.query("""
            SELECT id, line_number, description, quantity, unit_price, tax_rate, line_subtotal, tax_amount, line_total
            FROM invoice_lines WHERE tenant_id = ? AND invoice_id = ? ORDER BY line_number
            """, (rs, row) -> new InvoiceLineView(rs.getObject("id", UUID.class), rs.getInt("line_number"),
            rs.getString("description"), rs.getBigDecimal("quantity"), rs.getBigDecimal("unit_price"),
            rs.getBigDecimal("tax_rate"), rs.getBigDecimal("line_subtotal"), rs.getBigDecimal("tax_amount"),
            rs.getBigDecimal("line_total")), tenant, id);
        return new InvoiceView(h.id(), h.type(), h.number(), h.partnerId(), h.fiscalPeriodId(), h.invoiceDate(),
                h.dueDate(), h.currencyCode(), h.subtotal(), h.taxTotal(), h.grandTotal(), h.status(),
                h.journalEntryId(), h.notes(), h.createdBy(), h.postedBy(), h.postedAt(), h.createdAt(), lines);
    }
    private static InvoiceView map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new InvoiceView(rs.getObject("id", UUID.class), rs.getString("invoice_type"),
                rs.getString("invoice_number"), rs.getObject("partner_id", UUID.class),
                rs.getObject("fiscal_period_id", UUID.class), rs.getDate("invoice_date").toLocalDate(),
                rs.getDate("due_date").toLocalDate(), rs.getString("currency_code"),
                rs.getBigDecimal("subtotal"), rs.getBigDecimal("tax_total"), rs.getBigDecimal("grand_total"),
                rs.getString("status"), rs.getObject("journal_entry_id", UUID.class), rs.getString("notes"),
                rs.getString("created_by"), rs.getString("posted_by"),
                rs.getTimestamp("posted_at") == null ? null : rs.getTimestamp("posted_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(), List.of());
    }
    private static String normalize(String value, Set<String> allowed, String label) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().toUpperCase();
        if (!allowed.contains(normalized)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported " + label);
        return normalized;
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

    public record InvoiceRequest(@NotBlank @Size(max=50) String invoiceNumber, @NotBlank String type,
        @NotNull UUID partnerId, @NotNull UUID fiscalPeriodId, @NotNull LocalDate invoiceDate,
        @NotNull LocalDate dueDate, @NotBlank @jakarta.validation.constraints.Pattern(regexp="[A-Za-z]{3}") String currencyCode,
        @NotEmpty @Size(min=1, max=200) List<@Valid InvoiceLineRequest> lines, @Size(max=1000) String notes) {}
    public record InvoiceLineRequest(@NotBlank @Size(max=300) String description,
        @NotNull @DecimalMin(value="0.0001") @Digits(integer=15, fraction=4) BigDecimal quantity,
        @NotNull @DecimalMin(value="0.0000") @Digits(integer=15, fraction=4) BigDecimal unitPrice,
        @NotNull @DecimalMin(value="0.0000") @Digits(integer=3, fraction=4) BigDecimal taxRate) {}
    public record PostingAccounts(@NotNull UUID partyAccountId, @NotNull UUID tradingAccountId, UUID taxAccountId) {}
    public record InvoicePage(List<InvoiceView> items, long total, int page, int size) {}
    public record InvoiceView(UUID id, String type, String number, UUID partnerId, UUID fiscalPeriodId,
        LocalDate invoiceDate, LocalDate dueDate, String currencyCode, BigDecimal subtotal, BigDecimal taxTotal,
        BigDecimal grandTotal, String status, UUID journalEntryId, String notes, String createdBy,
        String postedBy, Instant postedAt, Instant createdAt, List<InvoiceLineView> lines) {}
    public record InvoiceLineView(UUID id, int lineNumber, String description, BigDecimal quantity,
        BigDecimal unitPrice, BigDecimal taxRate, BigDecimal subtotal, BigDecimal tax, BigDecimal total) {}
    private record CalculatedLine(int number, String description, BigDecimal quantity, BigDecimal unitPrice,
        BigDecimal taxRate, BigDecimal subtotal, BigDecimal tax, BigDecimal total) {}
    private record JournalLine(UUID accountId, String description, BigDecimal debit, BigDecimal credit) {}
    private record Period(UUID id, LocalDate start, LocalDate end, String status) {}
    private record Account(UUID id, String type, boolean active) {}
}
