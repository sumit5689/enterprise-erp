# Backend authentication (Phase 1)

## Local development bootstrap

The development administrator bootstrap is disabled by default in application configuration. For a local Docker run:

1. Copy the root `.env.example` to `.env`.
2. Change `DB_PASSWORD`, `JWT_SECRET`, and `ERP_BOOTSTRAP_ADMIN_PASSWORD` to unique local values.
3. Keep `ERP_BOOTSTRAP_ENABLED=true` only for an isolated development database.
4. Start the stack with `docker compose up --build`.

The bootstrap creates an ACTIVE tenant, an ACTIVE user, an ACTIVE tenant membership, and the `TENANT_ADMIN` role. If the email already exists, it reuses that account and does not reset its password. Use a fresh email for a first-time local bootstrap.

Never enable the development bootstrap in production. Set `ERP_BOOTSTRAP_ENABLED=false` and `AUTH_REFRESH_COOKIE_SECURE=true) behind HTTPS.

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

Returns a short-lived JWT access token in the JSON response and sets the refresh token in an HttpOnly, SameSite=Lax cookie scoped to `/api/v1/auth`.

### Refresh

```http
POST /api/v1/auth/refresh
Cookie: erp_refresh=...
```

Rotates the refresh token. The previous token is revoked and only its SHA-256 hash is stored in PostgreSQL.

### Current user

```http
GET /api/v1/auth/me
Authorization: Bearer <access-token>
```

Returns the authenticated user, tenant, membership, and role authorities.

### Logout

```http
POST /api/v1/auth/logout
Cookie: erp_refresh=...
```

Revokes the refresh token and clears the cookie. Existing access tokens remain valid until their short expiry (default 15 minutes).

## Security notes / current boundaries

- Login requires an ACTIVE user, ACTIVE tenant, and ACTIVE tenant membership.
- Passwords are verified using BCrypt (work factor 12).
- Refresh tokens are cryptographically random, stored only as SHA-256 hashes, rotated on use, and expire after 30 days.
- JWT access tokens carry user, tenant, membership, and role claims.
- The JWT filter places tenant and membership identifiers on the request for downstream tenant-context integration.
- This phase does not yet implement tenant-wide row-level security, permission-to-role policy enforcement, password reset, MFA, account lockout/rate limiting, or revocation of already-issued access JWTs. Do not expose this starter as a production identity service until those controls and integration tests are completed.
