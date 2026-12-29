# MAHAKAL Repository Engineering Rules

## Architecture & Stack
- **Client**: Android Kotlin / Jetpack Compose / Room (`app/src/main/java/com/example/`). Active screens live under `ui/screens/`; `MahakalRepository` is the single client-server bridge.
- **Backend**: Python stdlib `ThreadingHTTPServer` (`backend/server.py`) connecting to PostgreSQL over TLS (`ssl.CERT_REQUIRED`, `check_hostname = True`, SCRAM-SHA-256). Migrations live under `backend/migrations/V*__*.sql` (additive, zero-downtime).
- **Non-Monetary Mandate**: Strictly virtual coins only. Never integrate fiat payment gateways, crypto, or cash-out features.

## Critical Cross-Stack Invariants
1. **Wire-Protocol String Typing**: `PgConnectionPool` decodes all PostgreSQL column values as Python `str` (or `None`). Always cast numeric/boolean fields explicitly in `backend/server.py` serializers AND parse defensively in Android (`Number` or `String`).
2. **SQL Safety**: Always format SQL parameters through `escape_sql(...)` (checking `bool` before `int`), never raw string interpolation.
3. **Server Authority**: Never synthesize local fake IDs/balances or swallow HTTP errors in `MahakalRepository` / `MahakalViewModel`. Update Room only after server confirmation and always surface failures via `SnackbarHost` / `loginError`.
4. **Canonical Field Names**:
   - Audit logs: `id` (not `log_id`).
   - Notifications: `body`, `type` (not `message`, `notification_type`).
   - Transactions: include `source_owner_id`, `destination_owner_id`, `source_name`, `destination_name` for accurate credit/debit attribution.
   - Games: sync `options` into `GameEntity.optionsJson`, treat `OPEN`, `ACTIVE`, and `SCHEDULED` as playable, and match `optionId` / `optionCode` strictly against `game_options` for that `game_id`.
   - Security: enforce `mustChangePassword` in `MainActivity`, require passwords >= 8 chars, rotate refresh tokens with reuse detection, and preserve `CERT_REQUIRED` TLS checks.

## Verification & Release Gates
- Run backend tests: `python3 backend/tests/test_server_full_e2e.py` and `PYTHONPATH=. python3 backend/tests/test_tls_verification.py`.
- Keep `app/build.gradle.kts` identity aligned with `.github/workflows/android-release.yml` (`applicationId = "com.aistudio.mahakal.ledger"`, `versionName`, `versionCode`, production URL `https://mahakal-qo14.onrender.com`).
- Never commit secrets, keystores, or localhost/emulator URLs (`127.0.0.1`, `10.0.2.2`, `localhost`) into `app/src/`.
