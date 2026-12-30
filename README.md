# MAHAKAL

Authoritative, **strictly non-monetary virtual coin** management platform and prediction game arena featuring a hierarchical `ADMIN → AGENT → USER` RBAC model.

- **Android Client**: Kotlin, Jetpack Compose, Room cache, Retrofit/OkHttp with automatic 401 refresh-token rotation (`app/src/main/java/com/example/`).
- **Backend API**: Zero-dependency Python `ThreadingHTTPServer` (`backend/server.py`) connecting to PostgreSQL over verified TLS (`ssl.CERT_REQUIRED`, `check_hostname = True`, SCRAM-SHA-256).
- **Built-in Web Control Console**: Responsive zero-dependency UI (`backend/static/`) served directly at `/` and `/app`.

> **Non-Monetary Mandate**: All balances, transfers, recalls, treasury mints, entries, and rewards use virtual coins only. No fiat payment gateways, crypto, or cash-out features are included.

## Key Features

- **Authentication & Sessions**
  - Case-insensitive `login_id` matching and uniqueness (`LOWER(login_id)`).
  - Rotating access/refresh tokens with reuse detection (`TOKEN_REUSE_DETECTED`), brute-force rate limiting, temporary lockouts, and forced password change (`mustChangePassword`).
  - Admin password reset (`POST /v1/admin/accounts/reset-password`) and tenant-isolated Agent player status/reset endpoints (`POST /v1/agent/users/status`, `POST /v1/agent/users/reset-password`).
- **Double-Entry Virtual Coin Currency**
  - Idempotent coin transfers (`POST /v1/wallets/transfer`).
  - True double-entry recalls (`POST /v1/wallets/deduct`) returning deducted coins to the caller's wallet unless an Admin explicitly sends `burn: true`.
  - Admin-only idempotent virtual coin treasury top-up (`POST /v1/admin/wallets/mint`, capped at 10,000,000 per request).
  - Enriched transaction ledger with `source_owner_id`, `destination_owner_id`, `source_name`, and `destination_name`, plus reconciliation report (`GET /v1/admin/reports/reconciliation`).
- **Prediction Games**
  - Supports `OPEN`, `ACTIVE`, and `SCHEDULED` playable contests with per-game `game_options` (`COLOR_WHEEL`, `MATKA_SINGLE`, `LUCKY_DICE`, `JODI_PAIR`, `STANDARD`).
  - `24h` default entry window, automatic `+24h` extension on reopen, `is_entry_open` / `is_expired` indicators, `minCoins <= maxCoins` validation on edit, idempotent settlement (`POST /v1/admin/games/finalize-result`), cancel-with-auto-refund (`POST /v1/admin/games/cancel`), and Admin entries inspection (`GET /v1/admin/games/entries?gameId=...`).
- **Observability & Notifications**
  - In-app notifications (`body`, `type`, `status`) with mark-read support, audit logs (`id`), security events (`TENANT_ISOLATION_VIOLATION`, `UNAUTHORIZED_ACCESS`, `RATE_LIMIT_LOCKOUT`), and analytics dashboard.

## Local Verification

```bash
# 1. Backend full E2E suite (19 test groups, in-memory SQLite mock with string-typed rows)
python3 backend/tests/test_server_full_e2e.py

# 2. TLS certificate verification & source safety audit
PYTHONPATH=. python3 backend/tests/test_tls_verification.py

# 3. Migration SQL sanity check & Web Control Console JS syntax check
python3 test_migration_plan.py
node --check backend/static/app.js

# 4. Android JVM unit & Robolectric tests (requires Gradle 9.3.1 / AGP 9.1.1 / KSP 2.3.7)
./gradlew :app:testDebugUnitTest --no-daemon
```

## Hosting & Environment Variables

Deployed using `render.yaml` (`backend/Dockerfile`, `autoDeploy: true` from `main`) targeting `https://mahakal-qo14.onrender.com`:

| Variable | Required | Description |
| :--- | :--- | :--- |
| `DATABASE_URL` | Yes | PostgreSQL connection URL (`postgresql://...`, credentials automatically URL-decoded for SCRAM-SHA-256). |
| `BOOTSTRAP_ADMIN_PASSWORD` | On empty DB | Initial `admin` password (min 12 characters). Ignored once an `ADMIN` account exists. |
| `PORT` | Optional | Listening port (defaults to `8080`). |
| `CORS_ALLOWED_ORIGINS` | Optional | Comma-separated allowlist of origins (defaults to `*` when unset). |
| `APP_ENV` | Optional | Environment label (`production` in Docker/Render). |

On startup against a fresh empty database, `backend/server.py` automatically applies `backend/migrations/V1__Initial_Schema.sql`, runs additive V3 extensions (`games.api_link`, indexes), and records applied versions in `schema_migrations`.

## Android Release Identity

- `applicationId`: `com.aistudio.mahakal.ledger`
- `versionName`: `1.0.3` (`versionCode = 4`)
- Backend URL: `https://mahakal-qo14.onrender.com`
- CI Pipeline: `.github/workflows/ci.yml`
- Signed Release Pipeline: `.github/workflows/android-release.yml`

## Documentation

- [AGENTS.md](AGENTS.md) — Repository engineering rules and cross-stack invariants
- [ARCHITECTURE.md](ARCHITECTURE.md) — System architecture overview
- [API.md](API.md) — API endpoint contract notes
- [AUTHENTICATION.md](AUTHENTICATION.md) — Auth & session flow
- [RBAC.md](RBAC.md) — Role hierarchy & tenant isolation rules
- [DEPLOYMENT.md](DEPLOYMENT.md) — Hosting & operations guide
- [SECURITY.md](SECURITY.md) — Security controls
- [RELEASE.md](RELEASE.md) — Android release checklist
