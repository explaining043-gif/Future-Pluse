# Security Summary

Several backend database functions, row-level policies, Android API clients, and deployment checks were tightened so public or unprivileged callers cannot disrupt the cloud scanner, tamper with global signals, or overwrite another user's notification state.

### Key Protections Applied

1. **Privileged Recovery & Signal Expiry Locked to Server Role**
   - `public.recover_stalled_scanner_cycle()` and `public.expire_overdue_trading_signals(BIGINT)` now revoke execution privileges from `PUBLIC`, `anon`, and `authenticated`, permitting execution strictly by `postgres` and `service_role`.
   - Direct client calls to `recover_stalled_scanner_cycle` were removed from Android `SupabaseScannerApi` and `CloudScannerRepository`. Stalled cycle recovery now happens safely inside the server-side `scanner-dispatcher` (`acquire_scanner_cycle_or_recover`).

2. **Device Token & Notification Outbox Ownership Enforcement**
   - Legacy open `FOR ALL USING (true)` policies on `public.fcm_device_tokens` were dropped and replaced with strict `service_role` and authenticated row-owner policies (`auth.uid() = user_id`).
   - `public.upsert_fcm_device_token(...)` validates `device_id` format and `fcm_token` length, binds `user_id` strictly from `auth.uid()` for non-service callers, and blocks updating an existing device owned by another user (`SQLSTATE 42501`). Android `FcmTokenRepository` now invokes this hardened RPC instead of direct table writes.
   - `public.ack_notification_outbox(...)` validates `device_id` and `event_ids` bounds, verifies `auth.uid()` ownership when the target device is linked to a user account, and rejects any attempt to acknowledge outbox events belonging to another device (`SQLSTATE 42501`).
   - `public.sync_cloud_signals_cursor(...)` preserves intentional global reading of confirmed `trading_signals` while masking `outbox_event_id` and `outbox_status` to `NULL` unless the caller holds `service_role` or matches the device's ownership check.

3. **Edge Function Authentication & Key Hygiene**
   - Five internal/privileged Edge Functions (`scanner-worker`, `fcm-notifier`, `price-watcher`, `elliott-ai-analyzer`, `institutional-ai-analyst`) enforce strict `isServiceRoleAuthorized()` verification on every request.
   - `scanner-dispatcher` authorizes either `service_role` or verified project client keys/user JWTs via `authorizeDispatcherCaller()`, while restricting `force` lock bypass strictly to `service_role`.
   - Service-role keys are excluded from Android APK builds via Gradle safety checks (`SUPABASE_SERVICE_ROLE_BLOCKED`) and are never logged in Edge Function error outputs (`sanitizeLogMessage`).

4. **Observability, Idempotent Migrations & Deployment Safety**
   - `public.cron_http_dispatch_log`, `public.reconcile_cron_http_responses()`, and `public.get_cron_execution_diagnostics()` inspect `net._http_response` and `cron.job_run_details` to record HTTP status errors (`401`/`500`), timeouts, and cron SQL failures directly into `scanner_execution_logs`.
   - `scanner-dispatcher` distinguishes settled workers from pending workers beyond the 1.5s dispatch window (`workersAttempted`, `workersAccepted`, `workersInFlight`, `workersCompleted`, `workersFailed`) alongside durable `scanner_batches` counts, returning HTTP `502` if all worker dispatches fail.
   - `.github/workflows/main.yml` now fails strictly if `SUPABASE_ACCESS_TOKEN` is absent, verifies all 6 deployed Edge Functions via `supabase functions list`, and separates backend deployment from Android APK builds.

---

## PoC Verification

Local automated verification suites tested all updated authorization boundaries, migration constraints, async worker accounting helpers, and Android repository changes:

- `node --experimental-strip-types scripts/test_scanner_auth.ts`
  - Verified `isServiceRoleAuthorized()` rejects empty/missing headers, anon keys, and expired service JWTs; verifies rotated `service_role` JWTs via Auth Admin API; confirms all 5 privileged Edge Functions invoke `isServiceRoleAuthorized()` while `scanner-dispatcher` uses `authorizeDispatcherCaller()`.
- `node --experimental-strip-types scripts/test_cloud_scanner_e2e.ts`
  - Verified `20261209000000_repair_cloud_scanner_production.sql` revokes `recover_stalled_scanner_cycle()` and `expire_overdue_trading_signals(BIGINT)` from `PUBLIC, anon, authenticated` and enforces `42501` ownership rejections in `ack_notification_outbox`, `upsert_fcm_device_token`, and `sync_cloud_signals_cursor`.
  - Verified `raceWorkerInvocationsWithWindow()` reports unfinished tasks beyond the timeout window as `inFlight` (never `completed`), fast failures as `failed`, and zero accepted workers correctly triggers HTTP `502` handling.
  - Verified `.github/workflows/main.yml` exits non-zero when `SUPABASE_ACCESS_TOKEN` is missing and deploys all 6 Edge Functions cleanly.
  - Verified `20261205000000` policy idempotency, `push_migrations_via_api.mjs` strict preexisting-object checks, and `cron_http_dispatch_log` / `reconcile_cron_http_responses()` monitoring.
- `/opt/gradle/gradle-9.3.1/bin/gradle :app:testDebugUnitTest`
  - Verified Android client updates (`CloudScannerRepository`, `SupabaseScannerApi`, `FcmTokenRepository`, `SupabaseDeviceTokenApi`) compile and pass all JVM/Robolectric unit tests after removing client-side `recover_stalled_scanner_cycle` calls and migrating token upserts to the hardened RPC.

> Note: Live remote execution against the hosted Supabase project (`lfvwimnopnjprtexdsga`) requires deploying via GitHub Actions with `SUPABASE_ACCESS_TOKEN` configured and could not be executed directly from this offline container.
