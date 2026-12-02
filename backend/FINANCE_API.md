# Finance API (Phase 1)

All endpoints require a valid access token and tenant membership. Tenant identity is taken from the verified JWT; callers cannot submit a tenant ID.

## Permissions
- `finance:read`: read accounts, fiscal periods and journals
- `finance:manage`: create accounts/periods and draft journals; deactivate non-system accounts; close periods
- `finance:post`: post balanced draft journals

Existing `TENANT_ADMIN` roles receive these permissions through Flyway migration V6.

## Chart of Accounts
- `GET /api/v1/finance/accounts?type=ASSET&activeOnly=true`
- `POST /api/v1/finance/accounts`
- `PATCH /api/v1/finance/accounts/{accountId}/status`

Create body:
```json
{
  "code": "1000",
  "name": "Cash and cash equivalents",
  "type": "ASSET",
  "normalBalance": "DEBIT",
  "parentAccountId": null
}
```

Supported types: ASSET, LIABILITY, EQUITY, REVENUE, EXPENSE. Normal balance: DEBIT or CREDIT.

## Fiscal periods
- `GET /api/v1/finance/periods`
- `POST /api/v1/finance/periods`
- `PATCH /api/v1/finance/periods/{periodId}/close`

Create body:
```json
{ "name": "FY 2026-27", "startDate": "2026-04-01", "endDate": "2027-03-31" }
```

Open periods for a tenant may not overlap. A period cannot be closed while it contains draft journals.

## Journal entries
- `GET /api/v1/finance/journals?status=DRAFT`
- `POST /api/v1/finance/journals`
- `POST /api/v1/finance/journals/{journalId}/post`

Create body:
```json
{
  "fiscalPeriodId": "00000000-0000-0000-0000-000000000000",
  "journalNumber": "JV-0001",
  "entryDate": "2026-12-02",
  "description": "Initial cash funding",
  "reference": "OPENING-001",
  "lines": [
    { "accountId": "00000000-0000-0000-0000-000000000000", "description": "Cash", "debit": 1000.00, "credit": 0 },
    { "accountId": "00000000-0000-0000-0000-000000000000", "description": "Owner capital", "debit": 0, "credit": 1000.00 }
  ]
}
```

A journal requires at least two lines, exactly one positive side per line, active tenant-owned accounts, an open fiscal period containing the entry date, and equal non-zero debit and credit totals. Posting locks the journal and period and revalidates these rules.

## Phase boundary
This is the finance foundation only. General ledger balances, trial balance, posting reversal workflow, invoice/payment integration, tax rules, bank reconciliation, audit event history and finance UI are not part of this phase. Run the Flyway migration and Maven tests against PostgreSQL before using with real financial data.
