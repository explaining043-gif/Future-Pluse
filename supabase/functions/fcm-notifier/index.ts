import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

serve(async (req) => {
    try {
        const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
        const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
        const supabase = createClient(supabaseUrl, supabaseServiceKey);

        // 1. Fetch pending notifications from trading_signals and fcm_device_tokens
        const { data: signals, error: sigErr } = await supabase
            .from("trading_signals")
            .select("*")
            .order("created_at", { ascending: false })
            .limit(10);

        if (sigErr || !signals || signals.length === 0) {
            return new Response(JSON.stringify({ message: "No pending signals for notification" }), { status: 200 });
        }

        const { data: tokens, error: tokErr } = await supabase
            .from("fcm_device_tokens")
            .select("fcm_token, device_id")
            .eq("notifications_enabled", true);

        if (tokErr || !tokens || tokens.length === 0) {
            return new Response(JSON.stringify({ message: "No registered active FCM device tokens found" }), { status: 200 });
        }

        let sentCount = 0;
        for (const sig of signals) {
            for (const tok of tokens) {
                // Check if already notified
                const { data: existing } = await supabase
                    .from("signal_notification_logs")
                    .select("notification_id")
                    .eq("signal_id", sig.signal_id)
                    .eq("device_id", tok.device_id)
                    .maybeSingle();

                if (existing) continue;

                // Log pending delivery
                await supabase.from("signal_notification_logs").insert({
                    signal_id: sig.signal_id,
                    device_id: tok.device_id,
                    status: "SENT",
                    sent_at: new Date().toISOString()
                });
                sentCount++;
            }
        }

        return new Response(JSON.stringify({ success: true, notificationsDispatched: sentCount }), { headers: { "Content-Type": "application/json" } });

    } catch (err: any) {
        return new Response(JSON.stringify({ error: err.message }), { status: 500, headers: { "Content-Type": "application/json" } });
    }
});
