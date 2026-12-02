# Payment & Receipt API (Phase 5)

All endpoints require an authenticated tenant membership. Tenant ID is derived from the verified JWT.

## Permissions
- `payment:read`: view receipts and vendor payments
- `payment:manage`: create draft receipts and payments
- `payment:post`: post payments and generate accounting journals

## Endpoints
- `GET /api/v1/payments?type=RECEIPT&status=POSTED&page=0&size=20`
- `GET /api/v1/payments/{paymentId}`
- `POST /api/v1/payments`
- `POST /api/v1/payments/{paymentId}/post`

## Create draft example
```json
{
  "paymentNumber": "RC-2026-0001",
  "type": "RECEIPT",
  "partnerId": "00000000-0000-0000-0000-000000000000",
  "fiscalPeriodId": "00000000-0000-0000-0000-000000000000",
  "paymentDate": "2026-12-02",
  "currencyCode": "INR",
  "amount": 11800,
  "method": "BANK_TRANSFER",
  "reference": "UTR-EXAMPLE",
  "allocations": [
    { "invoiceId": "00000000-0000-0000-0000-000000000000", "amount": 11800 }
  ]
}
```

Type is RECEIPT for customer receipts and PAYMENT for vendor payments. Methods: CASH, BANK_TRANSFER, CHEQUE, CARD, UPI, OTHER. Multiple invoices can be allocated in one transaction; all must belong to the same partner and currency. Allocation total must equal payment amount. Only POSTED matching invoices can be allocated. Partial payment of an invoice is supported; over-allocation is rejected again during posting.

## Posting example
```json
{
  "bankAccountId": "00000000-0000-0000-0000-000000000000",
  "partyAccountId": "00000000-0000-0000-0000-000000000000"
}
```
For customer RECEIPT: bank/cash account must be active ASSET and receivable account active ASSET; journal debits bank and credits receivables. For vendor PAYMENT: bank/cash account must be active ASSET and payable account active LIABILITY; journal debits payables and credits bank.

Posting locks the payment and invoices, rechecks current posted allocations and outstanding amounts, then creates and posts the journal and payment in a single transaction. Posted allocations drive outstanding balances; draft allocations do not reserve invoice balances. The current endpoint does not yet expose an aged receivables/payables report.

## Limitations
No unapplied/on-account payments, refunds, bounced cheques, bank reconciliation, payment reversals, allocation edits, payment gateway integration, FX conversion or tax withholding. Use the invoice currency only when it matches the actual settlement currency; exchange gain/loss handling is not implemented. Run Flyway and PostgreSQL concurrency/integration tests before production use.
