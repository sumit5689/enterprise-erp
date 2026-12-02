package com.enterprise.erp.finance.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance/reports")
public class FinanceReportsController {
    private final JdbcTemplate jdbc;

    public FinanceReportsController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/general-ledger")
    @PreAuthorize("hasAuthority('finance:read')")
    public LedgerPage generalLedger(HttpServletRequest request,
                                    @RequestParam UUID accountId,
                                    @RequestParam LocalDate fromDate,
                                    @RequestParam LocalDate toDate,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size) {
        UUID tenantId = tenantId(request);
        if (toDate.isBefore(fromDate))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "toDate must not precede fromDate");
        Account account = requireAccount(tenantId, accountId);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(200, Math.max(1, size));
        Long total = jdbc.queryForObject("""
                SELECT count(*)
                FROM journal_lines l JOIN journal_entries j
                  ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                WHERE l.tenant_id = ? AND l.account_id = ? AND j.status = 'POSTED'
                  AND j.entry_date BETWEEN ? AND ?
                """, Long.class, tenantId, accountId, fromDate, toDate);
        List<LedgerLine> lines = jdbc.query("""
                WITH ledger AS (
                    SELECT j.id AS journal_id, j.journal_number, j.entry_date, j.description AS journal_description,
                           l.id AS line_id, l.line_number, l.description AS line_description,
                           l.debit, l.credit,
                           SUM(l.debit - l.credit) OVER (
                               ORDER BY j.entry_date, j.created_at, j.id, l.line_number
                               ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW
                           ) AS running_net
                    FROM journal_lines l
                    JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                    WHERE l.tenant_id = ? AND l.account_id = ? AND j.status = 'POSTED'
                      AND j.entry_date <= ?
                )
                SELECT journal_id, journal_number, entry_date, journal_description,
                       line_id, line_number, line_description, debit, credit, running_net
                FROM ledger
                WHERE entry_date >= ?
                ORDER BY entry_date, journal_number, line_number
                LIMIT ? OFFSET ?
                """, (rs, row) -> new LedgerLine(
                rs.getObject("journal_id", UUID.class), rs.getString("journal_number"),
                rs.getDate("entry_date").toLocalDate(), rs.getString("journal_description"),
                rs.getObject("line_id", UUID.class), rs.getInt("line_number"),
                rs.getString("line_description"), rs.getBigDecimal("debit"),
                rs.getBigDecimal("credit"), rs.getBigDecimal("running_net")),
                tenantId, accountId, toDate, fromDate, safeSize, (long) safePage * safeSize);
        BigDecimal opening = jdbc.queryForObject("""
                SELECT COALESCE(SUM(l.debit - l.credit), 0)
                FROM journal_lines l JOIN journal_entries j
                  ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                WHERE l.tenant_id = ? AND l.account_id = ? AND j.status = 'POSTED'
                  AND j.entry_date < ?
                """, BigDecimal.class, tenantId, accountId, fromDate);
        return new LedgerPage(account, fromDate, toDate, opening, lines,
                total == null ? 0 : total, safePage, safeSize);
    }

    @GetMapping("/trial-balance")
    @PreAuthorize("hasAuthority('finance:read')")
    public TrialBalance trialBalance(HttpServletRequest request, @RequestParam LocalDate asOf) {
        UUID tenantId = tenantId(request);
        List<TrialBalanceLine> lines = jdbc.query("""
                SELECT a.id, a.account_code, a.account_name, a.account_type,
                       COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.debit ELSE 0 END), 0) AS total_debit,
                       COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.credit ELSE 0 END), 0) AS total_credit,
                       GREATEST(COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.debit - l.credit ELSE 0 END), 0), 0) AS debit_balance,
                       GREATEST(COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.credit - l.debit ELSE 0 END), 0), 0) AS credit_balance
                FROM chart_of_accounts a
                LEFT JOIN journal_lines l ON l.tenant_id = a.tenant_id AND l.account_id = a.id
                LEFT JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                    AND j.status = 'POSTED' AND j.entry_date <= ?
                WHERE a.tenant_id = ?
                GROUP BY a.id, a.account_code, a.account_name, a.account_type
                ORDER BY a.account_code
                """, (rs, row) -> new TrialBalanceLine(
                rs.getObject("id", UUID.class), rs.getString("account_code"),
                rs.getString("account_name"), rs.getString("account_type"),
                rs.getBigDecimal("total_debit"), rs.getBigDecimal("total_credit"),
                rs.getBigDecimal("debit_balance"), rs.getBigDecimal("credit_balance")),
                asOf, tenantId);
        BigDecimal debitTotal = lines.stream().map(TrialBalanceLine::debitBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal creditTotal = lines.stream().map(TrialBalanceLine::creditBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TrialBalance(asOf, lines, debitTotal, creditTotal, debitTotal.compareTo(creditTotal) == 0);
    }

    @GetMapping("/profit-and-loss")
    @PreAuthorize("hasAuthority('finance:read')")
    public ProfitAndLoss profitAndLoss(HttpServletRequest request,
                                       @RequestParam LocalDate fromDate,
                                       @RequestParam LocalDate toDate) {
        UUID tenantId = tenantId(request);
        if (toDate.isBefore(fromDate))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "toDate must not precede fromDate");
        List<ProfitLossLine> lines = jdbc.query("""
                SELECT a.id, a.account_code, a.account_name, a.account_type,
                       CASE WHEN a.account_type = 'REVENUE'
                            THEN COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.credit - l.debit ELSE 0 END), 0)
                            ELSE COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.debit - l.credit ELSE 0 END), 0) END AS amount
                FROM chart_of_accounts a
                LEFT JOIN journal_lines l ON l.tenant_id = a.tenant_id AND l.account_id = a.id
                LEFT JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                    AND j.status = 'POSTED' AND j.entry_date BETWEEN ? AND ?
                WHERE a.tenant_id = ? AND a.account_type IN ('REVENUE','EXPENSE')
                GROUP BY a.id, a.account_code, a.account_name, a.account_type
                ORDER BY a.account_type, a.account_code
                """, (rs, row) -> new ProfitLossLine(
                rs.getObject("id", UUID.class), rs.getString("account_code"),
                rs.getString("account_name"), rs.getString("account_type"),
                rs.getBigDecimal("amount")), fromDate, toDate, tenantId);
        BigDecimal revenue = lines.stream().filter(x -> "REVENUE".equals(x.type()))
                .map(ProfitLossLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal expense = lines.stream().filter(x -> "EXPENSE".equals(x.type()))
                .map(ProfitLossLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new ProfitAndLoss(fromDate, toDate, lines, revenue, expense, revenue.subtract(expense));
    }

    @GetMapping("/balance-sheet")
    @PreAuthorize("hasAuthority('finance:read')")
    public BalanceSheet balanceSheet(HttpServletRequest request, @RequestParam LocalDate asOf) {
        UUID tenantId = tenantId(request);
        List<BalanceSheetLine> lines = jdbc.query("""
                SELECT a.id, a.account_code, a.account_name, a.account_type,
                       CASE WHEN a.account_type = 'ASSET'
                            THEN COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.debit - l.credit ELSE 0 END), 0)
                            ELSE COALESCE(SUM(CASE WHEN j.id IS NOT NULL THEN l.credit - l.debit ELSE 0 END), 0) END AS balance
                FROM chart_of_accounts a
                LEFT JOIN journal_lines l ON l.tenant_id = a.tenant_id AND l.account_id = a.id
                LEFT JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                    AND j.status = 'POSTED' AND j.entry_date <= ?
                WHERE a.tenant_id = ? AND a.account_type IN ('ASSET','LIABILITY','EQUITY')
                GROUP BY a.id, a.account_code, a.account_name, a.account_type
                ORDER BY a.account_type, a.account_code
                """, (rs, row) -> new BalanceSheetLine(
                rs.getObject("id", UUID.class), rs.getString("account_code"),
                rs.getString("account_name"), rs.getString("account_type"),
                rs.getBigDecimal("balance")), asOf, tenantId);
        BigDecimal assets = sum(lines, "ASSET");
        BigDecimal liabilities = sum(lines, "LIABILITY");
        BigDecimal equity = sum(lines, "EQUITY");
        BigDecimal accumulatedEarnings = jdbc.queryForObject("""
                SELECT COALESCE(SUM(l.credit - l.debit), 0)
                FROM journal_lines l
                JOIN chart_of_accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                WHERE l.tenant_id = ? AND a.account_type = 'REVENUE'
                  AND j.status = 'POSTED' AND j.entry_date <= ?
                """, BigDecimal.class, tenantId, asOf).subtract(
                jdbc.queryForObject("""
                SELECT COALESCE(SUM(l.debit - l.credit), 0)
                FROM journal_lines l
                JOIN chart_of_accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                WHERE l.tenant_id = ? AND a.account_type = 'EXPENSE'
                  AND j.status = 'POSTED' AND j.entry_date <= ?
                """, BigDecimal.class, tenantId, asOf));
        BigDecimal totalEquity = equity.add(accumulatedEarnings);
        BigDecimal totalLiabilitiesAndEquity = liabilities.add(totalEquity);
        return new BalanceSheet(asOf, lines, assets, liabilities, equity,
                accumulatedEarnings, totalEquity, totalLiabilitiesAndEquity,
                assets.compareTo(totalLiabilitiesAndEquity) == 0);
    }

    private Account requireAccount(UUID tenantId, UUID accountId) {
        List<Account> accounts = jdbc.query("""
                SELECT id, account_code, account_name, account_type, normal_balance
                FROM chart_of_accounts WHERE tenant_id = ? AND id = ?
                """, (rs, row) -> new Account(rs.getObject("id", UUID.class),
                rs.getString("account_code"), rs.getString("account_name"),
                rs.getString("account_type"), rs.getString("normal_balance")), tenantId, accountId);
        if (accounts.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        return accounts.get(0);
    }

    private static BigDecimal sum(List<BalanceSheetLine> lines, String type) {
        return lines.stream().filter(x -> type.equals(x.type())).map(BalanceSheetLine::balance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static UUID tenantId(HttpServletRequest request) {
        try { return UUID.fromString(String.valueOf(request.getAttribute("tenantId"))); }
        catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant context is missing");
        }
    }

    public record Account(UUID id, String code, String name, String type, String normalBalance) {}
    public record LedgerLine(UUID journalId, String journalNumber, LocalDate entryDate,
                             String journalDescription, UUID lineId, int lineNumber,
                             String lineDescription, BigDecimal debit, BigDecimal credit,
                             BigDecimal runningNet) {}
    public record LedgerPage(Account account, LocalDate fromDate, LocalDate toDate,
                             BigDecimal openingNet, List<LedgerLine> items, long total,
                             int page, int size) {}
    public record TrialBalanceLine(UUID accountId, String accountCode, String accountName,
                                   String accountType, BigDecimal totalDebit, BigDecimal totalCredit,
                                   BigDecimal debitBalance, BigDecimal creditBalance) {}
    public record TrialBalance(LocalDate asOf, List<TrialBalanceLine> accounts,
                               BigDecimal totalDebits, BigDecimal totalCredits, boolean balanced) {}
    public record ProfitLossLine(UUID accountId, String accountCode, String accountName,
                                 String type, BigDecimal amount) {}
    public record ProfitAndLoss(LocalDate fromDate, LocalDate toDate, List<ProfitLossLine> accounts,
                                BigDecimal revenue, BigDecimal expenses, BigDecimal netProfit) {}
    public record BalanceSheetLine(UUID accountId, String accountCode, String accountName,
                                   String type, BigDecimal balance) {}
    public record BalanceSheet(LocalDate asOf, List<BalanceSheetLine> accounts,
                               BigDecimal assets, BigDecimal liabilities, BigDecimal equity,
                               BigDecimal accumulatedEarnings, BigDecimal totalEquity,
                               BigDecimal totalLiabilitiesAndEquity, boolean balanced) {}
}
