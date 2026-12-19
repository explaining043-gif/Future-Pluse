import fs from "node:fs";
import path from "node:path";

const projectRef = (process.env.SUPABASE_PROJECT_REF || "uxmnryqyfawlqskwsqxo").trim();
const accessToken = (process.env.SUPABASE_ACCESS_TOKEN || "").trim();
const serviceRoleKey = (process.env.SUPABASE_SERVICE_ROLE_KEY || "").trim();
const migrationsDir = path.resolve(process.cwd(), "supabase/migrations");

if (!accessToken) {
    console.error("Missing SUPABASE_ACCESS_TOKEN environment variable.");
    process.exit(1);
}

async function runSqlQuery(query) {
    const res = await fetch(`https://api.supabase.com/v1/projects/${projectRef}/database/query`, {
        method: "POST",
        headers: {
            "Authorization": `Bearer ${accessToken}`,
            "Content-Type": "application/json"
        },
        body: JSON.stringify({ query })
    });

    const text = await res.text();
    let parsed = null;
    try {
        parsed = text ? JSON.parse(text) : null;
    } catch {
        // Non-JSON response body
    }

    if (!res.ok) {
        const msg = parsed?.message || parsed?.error || text || `HTTP ${res.status}`;
        throw new Error(`Supabase Management API SQL error (${res.status}): ${msg}`);
    }
    return parsed;
}

async function detectPreexistingLiveState() {
    const rows = await runSqlQuery(`
        SELECT
            (to_regclass('public.scanner_cycles') IS NOT NULL
             AND to_regclass('public.scanner_symbols') IS NOT NULL
             AND to_regclass('public.scanner_tf_state') IS NOT NULL
             AND to_regclass('public.scanner_batches') IS NOT NULL
             AND to_regclass('public.trading_signals') IS NOT NULL
             AND to_regclass('public.scanner_execution_logs') IS NOT NULL
             AND to_regprocedure('public.complete_scanner_batch(uuid, integer, integer, text, integer)') IS NOT NULL) AS has_v1,
            (to_regprocedure('public.claim_scanner_batch(text, integer, uuid)') IS NOT NULL
             AND NOT has_function_privilege('anon', 'public.claim_scanner_batch(text, integer, uuid)', 'EXECUTE')) AS has_v1_revoked,
            (to_regprocedure('public.trigger_scanner_dispatcher()') IS NOT NULL
             AND EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'futurespulse-scanner-5m')) AS has_cron,
            (to_regclass('public.scanner_scheduler_lock') IS NOT NULL
             AND to_regclass('public.notification_outbox') IS NOT NULL
             AND EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trading_signals' AND column_name = 'engine_version'
             )
             AND to_regprocedure('public.acquire_scanner_cycle_or_recover(text, integer, integer, boolean)') IS NOT NULL
             AND to_regprocedure('public.claim_scanner_batch(text, integer, uuid)') IS NOT NULL
             AND to_regprocedure('public.complete_scanner_batch(uuid, integer, integer, text, integer)') IS NOT NULL
             AND to_regprocedure('public.get_scanner_health_summary()') IS NOT NULL
             AND to_regprocedure('public.sync_cloud_signals_cursor(text, timestamp with time zone, uuid, integer)') IS NOT NULL) AS has_v2,
            (to_regclass('public.fcm_device_tokens') IS NOT NULL
             AND EXISTS (
                SELECT 1 FROM pg_policies
                WHERE schemaname = 'public' AND tablename = 'fcm_device_tokens'
                  AND policyname IN (
                      'Allow public device token upsert and select',
                      'Allow authenticated owner access on fcm device tokens'
                  )
            )) AS has_fcm_rls,
            (to_regclass('public.elliott_wave_analyses') IS NOT NULL
             AND to_regclass('public.elliott_wave_events') IS NOT NULL
             AND to_regclass('public.elliott_ai_cache') IS NOT NULL
             AND EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trading_signals' AND column_name = 'elliott_wave_summary'
             )
             AND EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trading_signals' AND column_name = 'elliott_ai_insight'
             )) AS has_elliott,
            (to_regclass('public.institutional_ai_usage') IS NOT NULL
             AND to_regclass('public.institutional_ai_cache') IS NOT NULL
             AND to_regclass('public.institutional_ai_reviews') IS NOT NULL
             AND EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trading_signals' AND column_name = 'institutional_ai_summary'
             )
             AND to_regprocedure('public.reserve_institutional_ai_budget(text, text, integer)') IS NOT NULL) AS has_institutional_ai,
            (to_regclass('public.ai_model_versions') IS NOT NULL
             AND to_regclass('public.ai_market_analyses') IS NOT NULL
             AND to_regclass('public.ai_forecast_scenarios') IS NOT NULL
             AND to_regclass('public.ai_entry_setups') IS NOT NULL
             AND to_regclass('public.ai_confirmation_checks') IS NOT NULL
             AND to_regclass('public.ai_tool_call_logs') IS NOT NULL
             AND to_regclass('public.ai_decision_history') IS NOT NULL
             AND to_regclass('public.ai_forecast_performance') IS NOT NULL) AS has_chief_trader,
            (EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trading_signals' AND column_name = 'lifecycle_status'
            )
            AND EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trading_signals' AND column_name = 'expired_at'
            )
            AND to_regprocedure('public.upsert_fcm_device_token(text, text, text, text, text, boolean, uuid)') IS NOT NULL
            AND to_regprocedure('public.expire_overdue_trading_signals(bigint)') IS NOT NULL
            AND to_regprocedure('public.enqueue_signal_outbox_events(uuid[])') IS NOT NULL
            AND to_regprocedure('public.sync_signal_lifecycle_updates(timestamp with time zone)') IS NOT NULL) AS has_lifecycle;
    `);
    return Array.isArray(rows) && rows.length > 0 ? rows[0] : {};
}

function isAlreadyPresentInLiveDb(version, liveState) {
    switch (version) {
        case "20261201000000":
        case "20261201000002":
            return Boolean(liveState.has_v1);
        case "20261201000001":
            return Boolean(liveState.has_v1 && liveState.has_v1_revoked);
        case "20261201000003":
            return Boolean(liveState.has_cron);
        case "20261202000000":
            return Boolean(liveState.has_v2);
        case "20261202000001":
            return Boolean(liveState.has_fcm_rls);
        case "20261203000000":
            return Boolean(liveState.has_elliott);
        case "20261204000000":
            return Boolean(liveState.has_institutional_ai);
        case "20261205000000":
            return Boolean(liveState.has_chief_trader);
        case "20261206000000":
            return Boolean(liveState.has_lifecycle);
        default:
            return false;
    }
}

async function main() {
    if (!fs.existsSync(migrationsDir)) {
        console.log("No supabase/migrations directory found; skipping.");
        return;
    }

    const files = fs.readdirSync(migrationsDir)
        .filter((f) => /^\d+_.+\.sql$/.test(f))
        .sort();

    if (files.length === 0) {
        console.log("No migration files found; skipping.");
        return;
    }

    await runSqlQuery(`
        CREATE SCHEMA IF NOT EXISTS supabase_migrations;
        CREATE TABLE IF NOT EXISTS supabase_migrations.schema_migrations (
            version text PRIMARY KEY
        );
    `);

    const rows = await runSqlQuery(`SELECT version FROM supabase_migrations.schema_migrations;`);
    const appliedVersions = new Set(
        Array.isArray(rows) ? rows.map((r) => String(r.version)) : []
    );

    const liveState = await detectPreexistingLiveState();
    let appliedCount = 0;

    for (const file of files) {
        const version = file.split("_")[0];
        if (appliedVersions.has(version)) {
            console.log(`[SKIP] Migration ${file} already recorded in schema_migrations.`);
            continue;
        }

        if (isAlreadyPresentInLiveDb(version, liveState)) {
            const safeVersion = version.replace(/'/g, "''");
            await runSqlQuery(
                `INSERT INTO supabase_migrations.schema_migrations (version) VALUES ('${safeVersion}') ON CONFLICT (version) DO NOTHING;`
            );
            console.log(`[SYNC] Recorded pre-existing live migration ${file} in schema_migrations.`);
            continue;
        }

        const fullPath = path.join(migrationsDir, file);
        const sql = fs.readFileSync(fullPath, "utf8");
        console.log(`[APPLY] Running migration ${file} via Supabase Management API...`);
        await runSqlQuery(sql);

        const safeVersion = version.replace(/'/g, "''");
        await runSqlQuery(
            `INSERT INTO supabase_migrations.schema_migrations (version) VALUES ('${safeVersion}') ON CONFLICT (version) DO NOTHING;`
        );
        appliedCount++;
        console.log(`[DONE] Applied and recorded ${file}.`);
    }

    console.log(`Supabase Management API migration sync complete (${appliedCount} newly applied, ${files.length} total).`);

    if (serviceRoleKey) {
        const safeUrl = `https://${projectRef}.supabase.co`.replace(/'/g, "''");
        const safeKey = serviceRoleKey.replace(/'/g, "''");
        await runSqlQuery(`
            DO $$
            DECLARE
                v_url_id UUID;
                v_key_id UUID;
            BEGIN
                SELECT id INTO v_url_id FROM vault.secrets WHERE name = 'supabase_url' LIMIT 1;
                IF v_url_id IS NULL THEN
                    PERFORM vault.create_secret('${safeUrl}', 'supabase_url', 'Supabase project URL for pg_cron');
                ELSE
                    PERFORM vault.update_secret(v_url_id, '${safeUrl}', 'supabase_url', 'Supabase project URL for pg_cron');
                END IF;

                SELECT id INTO v_key_id FROM vault.secrets WHERE name = 'service_role_key' LIMIT 1;
                IF v_key_id IS NULL THEN
                    PERFORM vault.create_secret('${safeKey}', 'service_role_key', 'Supabase service role key for pg_cron');
                ELSE
                    PERFORM vault.update_secret(v_key_id, '${safeKey}', 'service_role_key', 'Supabase service role key for pg_cron');
                END IF;
            END $$;
        `);
        console.log(`Configured Vault secrets (supabase_url & service_role_key) for ${projectRef}.`);
    }
}

main().catch((err) => {
    console.error(err?.message || String(err));
    process.exit(1);
});
