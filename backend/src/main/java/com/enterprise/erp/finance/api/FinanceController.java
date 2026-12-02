package com.enterprise.erp.finance.api;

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
@RequestMapping("/api/v1/finance")
public class FinanceController {
    private static final Set<String> ACCOUNT_TYPES =
            Set.of("ASSET", "LIABILITY", "EQUITY", "REVENUE", "EXPENSE");
    private static final Set<String> NORMAL_BALANCES = Set.of("DEBIT", "CREDIT");
    private final JdbcTemplate jdbc;

    public FinanceController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/accounts")
    @PreAuthorize("hasAuthority('finance:read')")
    public List<AccountView> accounts(HttpServletRequest request,
                                      @RequestParam(required = false) String type,
                                      @RequestParam(defaultValue = "true") boolean activeOnly) {
        UUID tenantId = tenantId(request);
        String normalizedType = clean(type);
        if (normalizedType != null && !ACCOUNT_TYPES.contains(normalizedType.toUpperCase()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported account type");
        return jdbc.query("""
                SELECT id, account_code, account_name, account_type, normal_balance,
                       parent_account_id, is_system, is_active, created_at, updated_at
                FROM chart_of_accounts
                WHERE tenant_id = ? AND (? IS NULL OR account_type = ?)
                  AND (? = FALSE OR is_active = TRUE)
                ORDER BY account_code
                """, (rs, row) -> new AccountView(rs.getObject("id", UUID.class),
                rs.getString("account_code"), rs.getString("account_name"), rs.getString("account_type"),
                rs.getString("normal_balance"), rs.getObject("parent_account_id", UUID.class),
                rs.getBoolean("is_system"), rs.getBoolean("is_active"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()),
                tenantId, normalizedType == null ? null : normalizedType.toUpperCase(),
                normalizedType == null ? null : normalizedType.toUpperCase(), activeOnly);
    }

    @PostMapping("/accounts")
    @PreAuthorize("hasAuthority('finance:manage')")
    @Transactional
    public AccountView createAccount(HttpServletRequest request, @Valid @RequestBody AccountRequest body) {
        UUID tenantId = tenantId(request);
        String type = body.type().toUpperCase();
        String normal = body.normalBalance().toUpperCase();
        if (!ACCOUNT_TYPES.contains(type) || !NORMAL_BALANCES.contains(normal))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid account type or normal balance");
        if (body.parentAccountId() != null) requireAccount(tenantId, body.parentAccountId());
        try {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO chart_of_accounts(tenant_id, account_code, account_name, account_type,
                        normal_balance, parent_account_id)
                    VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, body.code().trim().toUpperCase(),
                    body.name().trim(), type, normal, body.parentAccountId());
            return findAccount(tenantId, id);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Account code already exists");
        }
    }

    @PatchMapping("/accounts/{accountId}/status")
    @PreAuthorize("hasAuthority('finance:manage')")
    @Transactional
    public AccountView setAccountStatus(HttpServletRequest request, @PathVariable UUID accountId,
                                        @Valid @RequestBody AccountStatusRequest body) {
        UUID tenantId = tenantId(request);
        int changed = jdbc.update("""
                UPDATE chart_of_accounts SET is_active = ?, updated_at = NOW()
                WHERE tenant_id = ? AND id = ? AND is_system = FALSE
                """, body.active(), tenantId, accountId);
        if (changed == 0) {
            AccountView account = findAccount(tenantId, accountId);
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    account.isSystem() ? "System accounts cannot be deactivated" : "Account was not updated");
        }
        return findAccount(tenantId, accountId);
    }

    @GetMapping("/periods")
    @PreAuthorize("hasAuthority('finance:read')")
    public List<PeriodView> periods(HttpServletRequest request) {
        return jdbc.query("""
                SELECT id, name, start_date, end_date, status, created_at
                FROM fiscal_periods WHERE tenant_id = ? ORDER BY start_date DESC
                """, (rs, row) -> new PeriodView(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getDate("start_date").toLocalDate(), rs.getDate("end_date").toLocalDate(),
                rs.getString("status"), rs.getTimestamp("created_at").toInstant()), tenantId(request));
    }

    @PostMapping("/periods")
    @PreAuthorize("hasAuthority('finance:manage')")
    @Transactional
    public PeriodView createPeriod(HttpServletRequest request, @Valid @RequestBody PeriodRequest body) {
        UUID tenantId = tenantId(request);
        if (body.endDate().isBefore(body.startDate()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Period end date must not precede start date");
        Integer overlap = jdbc.queryForObject("""
                SELECT count(*) FROM fiscal_periods
                WHERE tenant_id = ? AND status = 'OPEN'
                  AND daterange(start_date, end_date, '[]') && daterange(?, ?, '[]')
                """, Integer.class, tenantId, body.startDate(), body.endDate());
        if (overlap != null && overlap > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Open fiscal periods cannot overlap");
        UUID id = jdbc.queryForObject("""
                INSERT INTO fiscal_periods(tenant_id, name, start_date, end_date)
                VALUES (?, ?, ?, ?) RETURNING id
                """, UUID.class, tenantId, body.name().trim(), body.startDate(), body.endDate());
        return findPeriod(tenantId, id);
    }

    @PatchMapping("/periods/{periodId}/close")
    @PreAuthorize("hasAuthority('finance:manage')")
    @Transactional
    public PeriodView closePeriod(HttpServletRequest request, @PathVariable UUID periodId) {
        UUID tenantId = tenantId(request);
        Integer drafts = jdbc.queryForObject("""
                SELECT count(*) FROM journal_entries
                WHERE tenant_id = ? AND fiscal_period_id = ? AND status = 'DRAFT'
                """, Integer.class, tenantId, periodId);
        if (drafts != null && drafts > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Post or remove draft journals before closing this period");
        int changed = jdbc.update("""
                UPDATE fiscal_periods SET status = 'CLOSED'
                WHERE tenant_id = ? AND id = ? AND status = 'OPEN'
                """, tenantId, periodId);
        if (changed == 0) return findPeriod(tenantId, periodId);
        return findPeriod(tenantId, periodId);
    }

    @GetMapping("/journals")
    @PreAuthorize("hasAuthority('finance:read')")
    public List<JournalView> journals(HttpServletRequest request,
                                     @RequestParam(required = false) String status) {
        UUID tenantId = tenantId(request);
        String normalized = clean(status);
        if (normalized != null && !Set.of("DRAFT", "POSTED", "REVERSED").contains(normalized.toUpperCase()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported journal status");
        return jdbc.query("""
                SELECT id, journal_number, fiscal_period_id, entry_date, description, reference,
                       status, created_by, posted_by, posted_at, created_at
                FROM journal_entries WHERE tenant_id = ? AND (? IS NULL OR status = ?)
                ORDER BY entry_date DESC, created_at DESC LIMIT 200
                """, (rs, row) -> mapJournal(rs), tenantId,
                normalized == null ? null : normalized.toUpperCase(),
                normalized == null ? null : normalized.toUpperCase());
    }

    @PostMapping("/journals")
    @PreAuthorize("hasAuthority('finance:manage')")
    @Transactional
    public JournalView createJournal(HttpServletRequest request, @Valid @RequestBody JournalRequest body) {
        UUID tenantId = tenantId(request);
        String actor = actor(request);
        PeriodView period = findPeriod(tenantId, body.fiscalPeriodId());
        if (!"OPEN".equals(period.status()) || body.entryDate().isBefore(period.startDate())
                || body.entryDate().isAfter(period.endDate()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Journal date must fall inside an open fiscal period");
        if (body.lines().size() < 2)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A journal requires at least two lines");
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (JournalLineRequest line : body.lines()) {
            if (line.debit().signum() < 0 || line.credit().signum() < 0
                    || (line.debit().signum() > 0) == (line.credit().signum() > 0))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each line must contain either debit or credit");
            AccountView account = requireAccount(tenantId, line.accountId());
            if (!account.active())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Inactive accounts cannot be used in journals");
            debit = debit.add(line.debit());
            credit = credit.add(line.credit());
        }
        if (debit.compareTo(credit) != 0 || debit.signum() <= 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Journal debits and credits must be equal and greater than zero");
        UUID journalId;
        try {
            journalId = jdbc.queryForObject("""
                    INSERT INTO journal_entries(tenant_id, fiscal_period_id, journal_number,
                        entry_date, description, reference, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """, UUID.class, tenantId, body.fiscalPeriodId(), body.journalNumber().trim().toUpperCase(),
                    body.entryDate(), body.description().trim(), clean(body.reference()), actor);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Journal number already exists");
        }
        int lineNo = 1;
        for (JournalLineRequest line : body.lines()) {
            jdbc.update("""
                    INSERT INTO journal_lines(tenant_id, journal_entry_id, line_number, account_id,
                        description, debit, credit)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, tenantId, journalId, lineNo++, line.accountId(), clean(line.description()),
                    line.debit(), line.credit());
        }
        return findJournal(tenantId, journalId);
    }

    @PostMapping("/journals/{journalId}/post")
    @PreAuthorize("hasAuthority('finance:post')")
    @Transactional
    public JournalView postJournal(HttpServletRequest request, @PathVariable UUID journalId) {
        UUID tenantId = tenantId(request);
        String actor = actor(request);
        List<String> statuses = jdbc.query("""
                SELECT status FROM journal_entries
                WHERE tenant_id = ? AND id = ? FOR UPDATE
                """, (rs, row) -> rs.getString(1), tenantId, journalId);
        if (statuses.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Journal not found");
        if (!"DRAFT".equals(statuses.get(0)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only draft journals can be posted");
        PeriodView period = jdbc.query("""
                SELECT id, name, start_date, end_date, status, created_at FROM fiscal_periods
                WHERE tenant_id = ? AND id = (SELECT fiscal_period_id FROM journal_entries WHERE tenant_id = ? AND id = ?)
                FOR UPDATE
                """, (rs, row) -> new PeriodView(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getDate("start_date").toLocalDate(), rs.getDate("end_date").toLocalDate(),
                rs.getString("status"), rs.getTimestamp("created_at").toInstant()), tenantId, tenantId, journalId)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fiscal period not found"));
        if (!"OPEN".equals(period.status()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fiscal period is closed");
        List<List<BigDecimal>> totals = jdbc.query("""
                SELECT COALESCE(sum(debit),0), COALESCE(sum(credit),0)
                FROM journal_lines WHERE tenant_id = ? AND journal_entry_id = ?
                """, (rs, row) -> List.of(rs.getBigDecimal(1), rs.getBigDecimal(2)), tenantId, journalId);
        if (totals.isEmpty() || totals.get(0).get(0).compareTo(totals.get(0).get(1)) != 0
                || totals.get(0).get(0).signum() <= 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Journal is not balanced");
        Integer inactive = jdbc.queryForObject("""
                SELECT count(*) FROM journal_lines l JOIN chart_of_accounts a
                  ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                WHERE l.tenant_id = ? AND l.journal_entry_id = ? AND a.is_active = FALSE
                """, Integer.class, tenantId, journalId);
        if (inactive != null && inactive > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Journal contains an inactive account");
        jdbc.update("""
                UPDATE journal_entries SET status = 'POSTED', posted_by = ?, posted_at = NOW(), updated_at = NOW()
                WHERE tenant_id = ? AND id = ? AND status = 'DRAFT'
                """, actor, tenantId, journalId);
        return findJournal(tenantId, journalId);
    }

    private AccountView requireAccount(UUID tenantId, UUID id) {
        return findAccount(tenantId, id);
    }

    private AccountView findAccount(UUID tenantId, UUID id) {
        List<AccountView> rows = jdbc.query("""
                SELECT id, account_code, account_name, account_type, normal_balance,
                       parent_account_id, is_system, is_active, created_at, updated_at
                FROM chart_of_accounts WHERE tenant_id = ? AND id = ?
                """, (rs, row) -> new AccountView(rs.getObject("id", UUID.class),
                rs.getString("account_code"), rs.getString("account_name"), rs.getString("account_type"),
                rs.getString("normal_balance"), rs.getObject("parent_account_id", UUID.class),
                rs.getBoolean("is_system"), rs.getBoolean("is_active"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()), tenantId, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        return rows.get(0);
    }

    private PeriodView findPeriod(UUID tenantId, UUID id) {
        List<PeriodView> rows = jdbc.query("""
                SELECT id, name, start_date, end_date, status, created_at
                FROM fiscal_periods WHERE tenant_id = ? AND id = ?
                """, (rs, row) -> new PeriodView(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getDate("start_date").toLocalDate(), rs.getDate("end_date").toLocalDate(),
                rs.getString("status"), rs.getTimestamp("created_at").toInstant()), tenantId, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Fiscal period not found");
        return rows.get(0);
    }

    private JournalView findJournal(UUID tenantId, UUID id) {
        List<JournalView> rows = jdbc.query("""
                SELECT id, journal_number, fiscal_period_id, entry_date, description, reference,
                       status, created_by, posted_by, posted_at, created_at
                FROM journal_entries WHERE tenant_id = ? AND id = ?
                """, (rs, row) -> mapJournal(rs), tenantId, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Journal not found");
        JournalView journal = rows.get(0);
        List<JournalLineView> lines = jdbc.query("""
                SELECT l.id, l.line_number, l.account_id, a.account_code, a.account_name,
                       l.description, l.debit, l.credit
                FROM journal_lines l JOIN chart_of_accounts a
                  ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                WHERE l.tenant_id = ? AND l.journal_entry_id = ? ORDER BY l.line_number
                """, (rs, row) -> new JournalLineView(rs.getObject("id", UUID.class),
                rs.getInt("line_number"), rs.getObject("account_id", UUID.class),
                rs.getString("account_code"), rs.getString("account_name"), rs.getString("description"),
                rs.getBigDecimal("debit"), rs.getBigDecimal("credit")), tenantId, id);
        return new JournalView(journal.id(), journal.journalNumber(), journal.fiscalPeriodId(),
                journal.entryDate(), journal.description(), journal.reference(), journal.status(),
                journal.createdBy(), journal.postedBy(), journal.postedAt(), journal.createdAt(), lines);
    }

    private static JournalView mapJournal(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new JournalView(rs.getObject("id", UUID.class), rs.getString("journal_number"),
                rs.getObject("fiscal_period_id", UUID.class), rs.getDate("entry_date").toLocalDate(),
                rs.getString("description"), rs.getString("reference"), rs.getString("status"),
                rs.getString("created_by"), rs.getString("posted_by"),
                rs.getTimestamp("posted_at") == null ? null : rs.getTimestamp("posted_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(), List.of());
    }

    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing"); }
    }
    private static String actor(HttpServletRequest request) {
        Object principal = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication() == null ? null
                : org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        if (principal == null || "anonymousUser".equals(principal))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated user is required");
        return String.valueOf(principal);
    }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    public record AccountRequest(@NotBlank @Size(max=30) String code, @NotBlank @Size(max=160) String name,
                                 @NotBlank String type, @NotBlank String normalBalance, UUID parentAccountId) {}
    public record AccountStatusRequest(boolean active) {}
    public record AccountView(UUID id, String code, String name, String type, String normalBalance,
                              UUID parentAccountId, boolean isSystem, boolean active, Instant createdAt, Instant updatedAt) {}
    public record PeriodRequest(@NotBlank @Size(max=100) String name, @NotNull LocalDate startDate,
                                @NotNull LocalDate endDate) {}
    public record PeriodView(UUID id, String name, LocalDate startDate, LocalDate endDate,
                             String status, Instant createdAt) {}
    public record JournalRequest(@NotNull UUID fiscalPeriodId, @NotBlank @Size(max=40) String journalNumber,
                                 @NotNull LocalDate entryDate, @NotBlank @Size(max=500) String description,
                                 @Size(max=100) String reference, @NotEmpty @Size(min=2, max=200) List<@Valid JournalLineRequest> lines) {}
    public record JournalLineRequest(@NotNull UUID accountId, @Size(max=300) String description,
                                     @NotNull @DecimalMin("0.0000") BigDecimal debit,
                                     @NotNull @DecimalMin("0.0000") BigDecimal credit) {}
    public record JournalView(UUID id, String journalNumber, UUID fiscalPeriodId, LocalDate entryDate,
                              String description, String reference, String status, String createdBy,
                              String postedBy, Instant postedAt, Instant createdAt, List<JournalLineView> lines) {}
    public record JournalLineView(UUID id, int lineNumber, UUID accountId, String accountCode,
                                  String accountName, String description, BigDecimal debit, BigDecimal credit) {}
}
