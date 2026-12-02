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
