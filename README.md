# Enterprise SaaS ERP — Phase 1 Foundation

A modular-monolith starter with a Next.js frontend, Spring Boot backend, PostgreSQL, Redis and Docker Compose.

## Prerequisites
- Docker Engine + Docker Compose v2
- Git (optional)

## Start
1. Copy `.env.example` to `.env`.
2. Replace `DB_PASSWORD` and `JWT_SECRET` with strong local values.
3. Run `docker compose up --build`.
4. Open:
   - Frontend: http://localhost:3000
   - Backend health: http://localhost:8080/api/v1/health
   - Actuator health: http://localhost:8080/actuator/health

Stop: `docker compose down`
Remove local database/cache data: `docker compose down -v` (destructive).

## Current scope
- Next.js App Router frontend with backend health indicator.
- Spring Boot modular package skeleton and health endpoint.
- PostgreSQL 17 and Redis 7.
- Flyway initial schema for tenants, users, memberships, companies, branches, roles and permissions.
- JWT bearer-token validation filter and BCrypt password encoder foundation; login, token issuance/refresh and tenant onboarding are intentionally not exposed until membership selection, token rotation/revocation and tenant-context enforcement are implemented in Phase 2/3.
- Docker health checks and persistent volumes.

## Important security notes
This is a development foundation, not a production-ready ERP. Do not expose it publicly as-is.
- Change all secrets in `.env`.
- Use TLS at the reverse proxy/load balancer.
- Configure a restricted DB role and enforce PostgreSQL RLS before tenant business data is introduced.
- Tenant context must be derived from authenticated membership, never trusted from a request body/header alone.
- Add refresh-token rotation/revocation, rate limiting, MFA, audit retention and backup/restore testing before production.
- The initial `users` table is a global identity table. `tenant_memberships` connects users to tenants.

## Backend package boundaries
`saas`, `identity`, `organization`, `shared` and future business domains are separate modules. Keep module APIs explicit; do not access another module's repositories directly.

## Useful commands
```bash
docker compose ps
docker compose logs -f backend
docker compose logs -f frontend
docker compose down
```
