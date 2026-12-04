/**
 * Supabase Edge Function: price-watcher
 * Runs scheduled and on-demand cloud monitoring cycles for active entry zones.
 */

import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import { runPriceWatcherCycle } from "../_shared/priceWatcher.ts";

Deno.serve(async (req) => {
    try {
        const supabaseUrl = Deno.env.get("SUPABASE_URL");
        const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
        if (!supabaseUrl || !supabaseServiceKey) {
            return new Response(JSON.stringify({ error: "Missing Supabase environment variables" }), {
                headers: { "Content-Type": "application/json" },
                status: 500
            });
        }

        if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
            return new Response(JSON.stringify({ error: "Unauthorized: service_role required" }), {
                headers: { "Content-Type": "application/json" },
                status: 401
            });
        }

        const supabase = createClient(supabaseUrl, supabaseServiceKey);
        const cycleResult = await runPriceWatcherCycle(supabase);

        return new Response(JSON.stringify({
            status: "SUCCESS",
            data: cycleResult,
            executedAt: new Date().toISOString()
        }), {
            headers: { "Content-Type": "application/json" },
            status: 200
        });
    } catch (err: any) {
        return new Response(JSON.stringify({ error: err?.message ?? String(err) }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }
});
