# Backend authentication and tenant security

## Local development bootstrap

The development administrator bootstrap is disabled by default in application configuration. For a local Docker run:

1. Copy the root `.env.example` to `.env`.
2. Change `DB_PASSWORD`, `JWT_SECRET`, and `ERP_BOOTSTRAP_ADMIN_PASSWORD` to unique local values.
3. Keep `ERP_BOOTSTRAP_ENABLED=true` only for an isolated development database.
4. Start the stack with `docker compose up --build`.

The bootstrap creates an ACTIVE tenant, an ACTIVE user, an ACTIVE tenant membership, and the `TENANT_ADMIN` role. It assigns the seeded permission catalogue to this development role. If the email already exists, it reuses that account and does not reset its password. Use a fresh email for a first-time local bootstrap.

Never enable the development bootstrap in production. Set `ERP_BOOTSTRAP_ENABLED=false` and `AUTH_REFRESH_COOKIE_SECURE=true` behind HTTPS.

## Authentication API

Base path: `/api/v1/auth`

### Login

```http
POST /api/v1/auth/login
Content-Type: application/json

{
  "email": "admin@example.com",
  "password": "your-local-password",
  "tenantSlug": "demo"
}
```

Returns a short-lived JWT access token with tenant role and permission claims. The refresh token is set in an HttpOnly, SameSite=Lax cookie scoped to `/api/v1/auth`.

Failed login attempts are rate-limited through Redis. The default is 10 failed attempts per normalized email + tenant + client IP in a 15-minute window. Configure with `AUTH_LOGIN_MAX_ATTEMPTS` and `AUTH_LOGIN_WINDOW_SECONDS`. Redis must be reachable for login requests. Behind a reverse proxy, configure trusted proxy handling before relying on client IP-based limits; this implementation uses the servlet remote address and does not trust arbitrary forwarding headers.

### Refresh, current user, logout

- `POST /api/v1/auth/refresh`: rotates the refresh token; only its SHA-256 hash is stored in PostgreSQL.
- `GET /api/v1/auth/me`: returns user, tenant, membership, roles, and permissions. Requires a Bearer access token.
- `POST /api/v1/auth/logout`: revokes the refresh token and clears the cookie. Already-issued access tokens remain valid until expiry (default 15 minutes).

## Tenant RBAC API

All endpoints below require the `rbac:manage` permission in the signed access token.

- `GET /api/v1/admin/permissions`: list the permission catalogue.
- `GET /api/v1/admin/roles`: list roles and permission assignments for the authenticated tenant only.
- `PUT /api/v1/admin/roles/{roleId}/permissions`: replace a role's permissions. The role is looked up using both its ID and the tenant ID from the verified JWT; unknown permission codes are rejected.

Permission codes seeded by migration V3:

- `company:read`, `company:manage`, `company:delete`
- `branch:read`, `branch:manage`, `branch:delete`
- `user:manage`, `rbac:manage`, `subscription:read`

Use method security on business endpoints, for example `@PreAuthorize("hasAuthority('company:read')")`. The UI must not be treated as an authorization boundary.

## PostgreSQL tenant isolation

Migration V3 enables and forces row-level security (RLS) on `companies`, `branches`, and `subscriptions`. For a request carrying a valid JWT, `TenantRlsContextFilter` starts a transaction and sets PostgreSQL's transaction-local `app.tenant_id` from the verified token claim. RLS policies compare each row's `tenant_id` with that setting. The application does not accept tenant identity from a client-supplied header or query parameter.

Important operational requirements:

- The runtime database role must not be a PostgreSQL superuser and must not have `BYPASSRLS`; `FORCE ROW LEVEL SECURITY` does not constrain superusers or roles with that attribute.
- Keep tenant-owned SQL predicates explicit as defense in depth, even where RLS applies.
- RLS is currently enabled on the three tenant-owned tables above. Apply equivalent policies to every new tenant-owned table in its migration before exposing it through an API.
- The request filter creates a transaction for authenticated tenant requests so the transaction-local setting remains active for downstream JDBC/JPA work. Avoid asynchronous database work that escapes that transaction; establish tenant context explicitly in background jobs.
- The identity tables are not RLS-protected in this migration because login and refresh must resolve a tenant before an authenticated tenant context exists. Their queries must continue to scope by tenant and membership IDs.

## Security status and remaining work

Implemented in this phase: JWT authentication, refresh-token rotation, Redis login throttling, tenant role/permission claims, tenant-scoped role management, and initial PostgreSQL RLS policies.

Still required before production: integration tests against PostgreSQL RLS with two tenants and the actual runtime DB role; permission-aware business endpoints; tenant-scoped user/membership administration; password reset and MFA; refresh-token replay-family revocation; access-token revocation strategy; audit logging; and trusted proxy configuration. Existing access tokens retain their permission claims until their 15-minute expiry, so permission changes take effect after token refresh/expiry. Do not expose this starter as a production identity service until the remaining controls and integration tests are completed.


## Tenant user administration

All endpoints below require a valid access token and the `user:manage` permission. The tenant is always taken from the verified JWT request context; clients cannot choose a tenant ID.

- `GET /api/v1/admin/users?page=0&size=20&search=&status=ACTIVE` — paginated tenant membership list, optional name/email search and status filter.
- `POST /api/v1/admin/users` — create a tenant membership. Body: `{ "email": "person@example.com", "fullName": "Person Name", "temporaryPassword": "change-this-password", "phone": "+91...", "jobTitle": "Accountant", "department": "Finance", "roleIds": ["<tenant-role-uuid>"] }`.
- `PATCH /api/v1/admin/users/{membershipId}` — update tenant-specific profile fields and optionally replace role assignments. Send `roleIds` to replace roles; omit it to keep existing roles.
- `PATCH /api/v1/admin/users/{membershipId}/status` — activate or suspend only this tenant membership. Body: `{ "status": "ACTIVE" }` or `{ "status": "SUSPENDED" }`.

An email address maps to a global login account. If that account already exists, the endpoint adds a membership to the current tenant without changing the existing password or profile name. Membership suspension is tenant-scoped and does not disable the user's access to other tenants. New accounts are created with the supplied temporary password; production onboarding should replace this with a single-use invitation/password-setup flow and audit events. Role IDs are validated against the active tenant before assignment.

Migration `V4__tenant_user_management.sql` adds tenant-specific phone, job title and department fields to memberships. This API has not yet been validated against a live PostgreSQL instance; run the backend test suite and PostgreSQL integration tests before production use.


## Company and branch management

These APIs use the tenant ID from the verified access-token context. They do not accept a tenant ID from the client. All database reads and writes include tenant predicates and are additionally covered by PostgreSQL RLS policies on `companies` and `branches`.

### Companies
- `GET /api/v1/companies` — list companies in the current tenant; requires `company:read`.
- `POST /api/v1/companies` — create a company; requires `company:manage`.
- `PATCH /api/v1/companies/{companyId}` — update company details; requires `company:manage`.
- `DELETE /api/v1/companies/{companyId}` — delete only when it has no branches; requires `company:delete`.

Example create body:
```json
{
  "name": "Acme India",
  "legalName": "Acme India Private Limited",
  "taxNumber": "GSTIN-EXAMPLE",
  "baseCurrency": "INR"
}
```

### Branches
- `GET /api/v1/branches` — list tenant branches; optional `companyId` filter; requires `branch:read`.
- `POST /api/v1/branches` — create a branch under a company belonging to the current tenant; requires `branch:manage`.
- `PATCH /api/v1/branches/{branchId}` — update branch/company assignment; requires `branch:manage`.
- `DELETE /api/v1/branches/{branchId}` — delete a branch; requires `branch:delete`.

Example create body:
```json
{
  "companyId": "COMPANY_UUID",
  "name": "New Delhi",
  "code": "DEL-01"
}
```

Duplicate company names and tenant-wide branch codes return HTTP 409. A branch cannot reference a company from another tenant. A company with existing branches cannot be deleted. These APIs are implemented on the feature branch but have not yet been compiled or exercised against PostgreSQL; validate migrations, permission claims, RLS and API behavior before merging or using production data.


## Employee management

Employee profiles are tenant-owned business records and can exist without a login account. An employee can optionally link to a user membership in the same tenant.

All endpoints derive tenant identity from the verified JWT context and require the listed permission:

- `GET /api/v1/employees?page=0&size=20&search=&status=ACTIVE&companyId=&branchId=&department=` — paginated list with optional search and filters; requires `employee:read`.
- `GET /api/v1/employees/{employeeId}` — tenant-scoped employee detail; requires `employee:read`.
- `POST /api/v1/employees` — create an employee; requires `employee:manage`.
- `PATCH /api/v1/employees/{employeeId}` — update the employee profile; requires `employee:manage`.
- `PATCH /api/v1/employees/{employeeId}/status` — update employment status; requires `employee:manage`.
- `DELETE /api/v1/employees/{employeeId}` — delete an employee; requires `employee:delete`.

Example create/update body:

```json
{
  "employeeCode": "EMP-0001",
  "firstName": "Aarav",
  "lastName": "Sharma",
  "workEmail": "aarav@example.com",
  "phone": "+91-9876543210",
  "department": "Engineering",
  "designation": "Software Engineer",
  "employmentType": "FULL_TIME",
  "status": "ACTIVE",
  "hireDate": "2026-12-01",
  "companyId": "COMPANY_UUID",
  "branchId": "BRANCH_UUID",
  "membershipId": null,
  "managerId": null
}
```

Supported employment types: `FULL_TIME`, `PART_TIME`, `CONTRACT`, `INTERN`, `CONSULTANT`. Supported statuses: `ACTIVE`, `INACTIVE`, `ON_LEAVE`, `TERMINATED`. Employee codes and non-null work emails are unique within a tenant. The database enforces tenant-safe company, branch, membership and manager references, and RLS is enabled and forced on the employee table. Migration V5 also grants the employee permission set to existing `TENANT_ADMIN` roles. The API and migration have not yet been validated against a live PostgreSQL instance; run backend compilation and PostgreSQL integration tests before merging or using production data.
