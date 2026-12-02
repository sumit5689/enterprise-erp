# Customer & Vendor Master API (Phase 3)

All endpoints require a valid access token and tenant membership. Tenant identity is taken from the verified JWT; clients must not submit a tenant ID.

## Permissions
- `partner:read`: list and view partner records
- `partner:manage`: create, update and activate/deactivate partner records

Existing `TENANT_ADMIN` roles receive both permissions through Flyway migration V7.

## Endpoints
- `GET /api/v1/partners?type=CUSTOMER&search=acme&activeOnly=true&page=0&size=20`
- `GET /api/v1/partners/{partnerId}`
- `POST /api/v1/partners`
- `PUT /api/v1/partners/{partnerId}` (complete replacement of editable fields)
- `PATCH /api/v1/partners/{partnerId}/status`

The type filter accepts CUSTOMER, VENDOR or BOTH. A BOTH record appears in either customer or vendor results. Page size is limited to 100.

## Create/update body
```json
{
  "code": "CUST-0001",
  "name": "Acme Industries Private Limited",
  "type": "CUSTOMER",
  "companyId": null,
  "displayName": "Acme Industries",
  "contactPerson": "Accounts Team",
  "email": "accounts@example.com",
  "phone": "+91-9876543210",
  "taxIdentifier": "GSTIN-EXAMPLE",
  "billingAddress": "New Delhi, India",
  "shippingAddress": "New Delhi, India",
  "paymentTermsDays": 30,
  "currencyCode": "INR"
}
```

`companyId` is optional; when supplied it must belong to the authenticated tenant. Partner codes are unique within a tenant. Tax identifiers are stored as supplied and are not yet validated against jurisdiction-specific GST/VAT rules. Currency is an ISO-style three-letter code; exchange rates and multi-currency accounting are not part of this phase.

## Data and security
Migration V7 creates `business_partners`, tenant-safe company relationship, indexes, and forced PostgreSQL row-level security. The application also scopes every query by the tenant from the verified JWT. This phase contains master data only; invoices, receivables/payables, receipts/payments and automatic journals will follow as separate phases.
