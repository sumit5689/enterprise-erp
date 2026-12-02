# Enterprise SaaS ERP

A multi-tenant ERP foundation built as a modular monolith.

## Technology
- Frontend: Next.js 15, React 19, TypeScript, Tailwind CSS 4
- Backend: Java 21, Spring Boot 3.5
- Data: PostgreSQL 17, Flyway migrations, Redis 7
- Runtime: Docker Compose

## Implemented modules

### Identity and tenant security
- JWT access tokens and rotating HttpOnly refresh cookies
- BCrypt password verification and Redis-backed login throttling
- Tenant-scoped roles and permissions
- PostgreSQL row-level security for tenant-owned business tables

### Organization and people administration
- Tenant user and membership administration
- Company and branch management
- Employee directory, employment status, reporting manager, company/branch assignment
- Tenant-scoped API permissions and RLS for employee records

### Web application
- Sign-in screen with tenant slug
- Protected admin workspace and overview dashboard
- Company, branch, user and employee administration screens
- Search, pagination where supported, create/update and status/delete actions
- Browser API base URL configured with `NEXT_PUBLIC_API_BASE_URL`

## Run with Docker

1. Copy `.env.example` to `.env`.
2. Change `DB_PASSWORD`, `JWT_SECRET` (at least 32 random bytes), and `ERP_BOOTSTRAP_ADMIN_PASSWORD`.
3. For local development only, keep `ERP_BOOTSTRAP_ENABLED=true`. The bootstrap creates the demo tenant and administrator if they do not already exist.
4. Run:

   ```bash
   docker compose up --build
   ```

5. Open:
   - Web: http://localhost:3000
   - Backend health: http://localhost:8080/api/v1/health

The default local tenant slug is `demo`. Use the email and password you configured in `.env` for the development bootstrap. Do not commit `.env` or use example credentials in production.

If the browser accesses the backend at a different host or port, set `NEXT_PUBLIC_API_BASE_URL` in `.env` to the browser-reachable backend URL and rebuild the frontend image.

## Validation and production status

The frontend and backend source are committed to the feature branch. Docker build, Maven compilation, browser flows, database migrations, PostgreSQL RLS behavior and two-tenant isolation have not yet been verified in a live environment. Run these checks before merging or using production data.

This repository is a development foundation, not a production-ready ERP. Production rollout still requires comprehensive automated tests, invitation/password setup, audit trails, MFA, proxy-aware rate limiting, secrets management, backups, observability and security review.
