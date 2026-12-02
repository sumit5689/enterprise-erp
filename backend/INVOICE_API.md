# Sales & Purchase Invoice API (Phase 4)

All routes require an authenticated tenant membership. Tenant identity comes from the verified JWT and is never accepted from the request body.

## Permissions
- `invoice:read`: list and read invoices
- `invoice:manage`: create draft invoices
- `invoice:post`: post an invoice and create its accounting journal atomically

## Routes
- `GET /api/v1/invoices?type=SALES&status=DRAFT&page=0&size=20`
- `GET /api/v1/invoices/{invoiceId}`
- `POST /api/v1/invoices` — creates a DRAFT sales or purchase invoice
- `POST /api/v1/invoices/{invoiceId}/post` — posts and creates the linked journal

## Draft request
```json
{
  "invoiceNumber": "SI-2026-0001",
  "type": "SALES",
  "partnerId": "00000000-0000-0000-0000-000000000000",
  "fiscalPeriodId": "00000000-0000-0000-0000-000000000000",
  "invoiceDate": "2026-12-02",
  "dueDate": "2027-01-01",
  "currencyCode": "INR",
  "notes": "Service invoice",
  "lines": [
    { "description": "Implementation services", "quantity": 2, "unitPrice": 10000, "taxRate": 18 }
  ]
}
```

## Posting request
```json
{
  "partyAccountId": "00000000-0000-0000-0000-000000000000",
  "tradingAccountId": "00000000-0000-0000-0000-000000000000",
  "taxAccountId": "00000000-0000-0000-0000-000000000000"
}
```
For SALES, party account must be ASSET (receivable), trading account REVENUE, and tax account LIABILITY (output tax). For PURCHASE, party account must be LIABILITY (payable), trading account EXPENSE, and tax account ASSET (input tax). Tax account is required only when tax total is non-zero. Accounts must belong to the tenant and be active.

## Accounting behaviour
- Sales: debit receivables for gross; credit revenue for net; credit output tax for tax.
- Purchase: debit expense for net; debit input tax for tax; credit payables for gross.
- Invoice and journal are posted in one database transaction. A journal number is generated with an AUTO-SI- or AUTO-PI- prefix and the invoice number as suffix.
- Draft invoice lines store quantity, unit price, tax rate and calculated totals (4 decimal places). Tax is a simple percentage calculation; this is not a GST compliance engine.

## Important limitations
No invoice editing/deletion, credit/debit notes, partial payments, receipt/payment allocation, GST place-of-supply rules, HSN/SAC, TDS, withholding, e-invoicing, exchange-rate conversion or tax return filing. Invoice currency is stored but no FX conversion is performed; use only the tenant's base currency until multi-currency posting is implemented. Validate tax treatment with an accountant and test migrations, posting and reports against controlled datasets before real use.
