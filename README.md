# Enterprise SaaS ERP — Phase 1 Foundation

This repository contains the Phase 1 starter source bundle. Extract `enterprise-erp-phase1.tar.gz` to get the complete monorepo.

## Stack
- Next.js 15 / React 19 frontend
- Java 21 / Spring Boot 3.5 backend
- PostgreSQL 17, Redis 7, Flyway
- Docker Compose

## Run locally
1. Extract the archive.
2. Copy `.env.example` to `.env` and replace the local secrets.
3. Run `docker compose up --build`.
4. Open `http://localhost:3000` and `http://localhost:8080/api/v1/health`.

This is a development foundation, not production-ready. Review the SECURITY documentation and README inside the archive before exposing any service publicly.
