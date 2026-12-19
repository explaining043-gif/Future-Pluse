/**
 * Autonomous Cloud Price Watcher for FuturePlus Institutional AI Trader.
 * Monitors active predictive entry zones, detects zone arrival and invalidation,
 * triggers Gemini re-analysis and fresh confirmation, and transitions state safely.
 */

import { buildInternalServiceHeaders } from "./auth.ts";
import { fetchBinanceMarkPrice } from "./binance.ts";
import { evaluateZoneConfirmation, type ZoneConfirmationOutcome } from "./geminiConfirmationEngine.ts";
import type { PredictiveEntryZone } from "./geminiChiefTrader.ts";
import { sanitizeLogMessage } from "./logger.ts";
import { buildSetupFingerprint } from "./signalLifecycle.ts";

export interface ActiveSetupRow {
    id: string;
    forecast_id: string;
    symbol: string;
    direction: "LONG" | "SHORT";
    entry_zone_low: number;
    entry_zone_high: number;
    preferred_entry_price: number;
    structural_stop_loss: number;
    tp1: number;
    tp2: number;
    tp3: number;
    expected_risk_reward: number;
    invalidation_price: number;
    expires_at_ms: number;
    setup_status: string;
    setup_payload_json?: PredictiveEntryZone;
}

export interface PriceWatcherCycleResult {
    scannedCount: number;
    expiredCount: number;
    invalidatedCount: number;
    zoneReachedCount: number;
    confirmedTradesCount: number;
    rejectedCount: number;
    waitingCount: number;
    outboxEnqueuedCount: number;
}

export async function runPriceWatcherCycle(
    supabase: any,
    nowMs = Date.now(),
    requestId?: string
): Promise<PriceWatcherCycleResult> {
    const result: PriceWatcherCycleResult = {
        scannedCount: 0,
        expiredCount: 0,
        invalidatedCount: 0,
        zoneReachedCount: 0,
        confirmedTradesCount: 0,
        rejectedCount: 0,
        waitingCount: 0,
        outboxEnqueuedCount: 0
    };

    // 0. Sweep bulk overdue WATCHING_ZONE setups to EXPIRED first
    const nowIso = new Date(nowMs).toISOString();
    const { count: bulkExpiredCount, error: expireSweepErr } = await supabase
        .from("ai_entry_setups")
        .update({
            setup_status: "EXPIRED",
            status_reason: "Forecast expired before zone reached",
            updated_at: nowIso
        }, { count: "exact" })
        .eq("setup_status", "WATCHING_ZONE")
        .gt("expires_at_ms", 0)
        .lte("expires_at_ms", nowMs);

    if (expireSweepErr) {
        console.warn(`[price-watcher] expire sweep warning: ${sanitizeLogMessage(expireSweepErr.message)}`);
    }
    result.expiredCount += Number(bulkExpiredCount ?? 0);

    // 1. Fetch active setups in WATCHING_ZONE state (omit heavy setup_payload_json until ZONE_REACHED)
    const { data: setups, error } = await supabase
        .from("ai_entry_setups")
        .select("id, forecast_id, symbol, direction, entry_zone_low, entry_zone_high, preferred_entry_price, structural_stop_loss, tp1, tp2, tp3, expected_risk_reward, invalidation_price, expires_at_ms, setup_status")
        .eq("setup_status", "WATCHING_ZONE")
        .gt("expires_at_ms", nowMs)
        .order("created_at", { ascending: false })
        .limit(30);

    if (error) {
        throw new Error(`Failed to load active ai_entry_setups: ${error.message}`);
    }
    if (!Array.isArray(setups) || setups.length === 0) {
        return result;
    }

    result.scannedCount = setups.length;

    // 2. Process each setup
    for (const setup of setups as ActiveSetupRow[]) {
        const symbol = setup.symbol;
        const direction = setup.direction;
        const isLong = direction === "LONG";

        // Fetch current live mark price
        const markInfo = await fetchBinanceMarkPrice(symbol).catch((priceErr) => {
            console.warn(`[price-watcher] mark price fetch warning (${symbol}): ${sanitizeLogMessage(priceErr)}`);
            return null;
        });
        if (!markInfo) continue;

        const currentPrice = markInfo.markPrice;

        // Check invalidation before zone touch
        const isInvalidated = isLong
            ? currentPrice <= setup.invalidation_price
            : currentPrice >= setup.invalidation_price;

        if (isInvalidated) {
            const { data: claimedInv } = await supabase
                .from("ai_entry_setups")
                .update({
                    setup_status: "INVALIDATED",
                    status_reason: `Price ${currentPrice} reached invalidation level ${setup.invalidation_price}`,
                    updated_at: nowIso
                })
                .eq("id", setup.id)
                .eq("setup_status", "WATCHING_ZONE")
                .select("id")
                .maybeSingle();

            if (claimedInv) result.invalidatedCount++;
            continue;
        }

        // Check zone arrival: entry_zone_low <= price <= entry_zone_high
        const inZone = isLong
            ? (currentPrice <= setup.entry_zone_high && currentPrice >= setup.entry_zone_low * 0.998)
            : (currentPrice >= setup.entry_zone_low && currentPrice <= setup.entry_zone_high * 1.002);

        if (!inZone) {
            // Still waiting for price to reach zone
            continue;
        }

        // Atomic claim: transition from WATCHING_ZONE to ZONE_REACHED
        const { data: claimedZone } = await supabase
            .from("ai_entry_setups")
            .update({
                setup_status: "ZONE_REACHED",
                status_reason: `Price entered zone: ${currentPrice} in [${setup.entry_zone_low}, ${setup.entry_zone_high}]`,
                updated_at: nowIso
            })
            .eq("id", setup.id)
            .eq("setup_status", "WATCHING_ZONE")
            .select("id")
            .maybeSingle();

        if (!claimedZone) {
            // Already claimed by another concurrent tick
            continue;
        }

        result.zoneReachedCount++;

        // Lazy-fetch setup_payload_json only when price enters zone
        const { data: fullPayloadRow } = await supabase
            .from("ai_entry_setups")
            .select("setup_payload_json")
            .eq("id", setup.id)
            .maybeSingle();

        // Perform fresh market data confirmation analysis
        const confirmationOutcome = await evaluateZoneConfirmation({
            setupId: setup.id,
            setup: fullPayloadRow?.setup_payload_json || setup.setup_payload_json || {
                symbol,
                direction,
                entryZoneLow: setup.entry_zone_low,
                entryZoneHigh: setup.entry_zone_high,
                preferredEntryPrice: setup.preferred_entry_price,
                structuralStopLoss: setup.structural_stop_loss,
                tp1: setup.tp1,
                tp2: setup.tp2,
                tp3: setup.tp3,
                expectedRiskReward: setup.expected_risk_reward,
                confirmationConditions: [],
                invalidationPrice: setup.invalidation_price,
                expiresAtMs: setup.expires_at_ms,
                supportingEvidence: [],
                opposingEvidence: [],
                setupStatus: "WATCHING_ZONE"
            },
            nowMs
        });

        // Record confirmation check in ai_confirmation_checks table
        const { error: checkInsErr } = await supabase.from("ai_confirmation_checks").insert({
            setup_id: setup.id,
            symbol,
            direction,
            decision: confirmationOutcome.decision,
            audit_json: confirmationOutcome.audit,
            risk_firewall_json: confirmationOutcome.riskFirewall,
            execution_price: confirmationOutcome.executionPrice,
            reason: confirmationOutcome.reason,
            passed_checks: confirmationOutcome.audit.passedCheckCount,
            checked_at: nowIso
        });
        if (checkInsErr) {
            console.warn(`[price-watcher] ai_confirmation_checks insert warning (${symbol}): ${sanitizeLogMessage(checkInsErr.message)}`);
        }

        if (confirmationOutcome.decision === "CONFIRM_LONG" || confirmationOutcome.decision === "CONFIRM_SHORT") {
            const confirmedStatus = confirmationOutcome.decision;
            result.confirmedTradesCount++;

            // Update setup status to CONFIRMED
            const { error: updErr } = await supabase.from("ai_entry_setups").update({
                setup_status: confirmedStatus,
                status_reason: confirmationOutcome.reason,
                confirmed_at: nowIso,
                updated_at: nowIso
            }).eq("id", setup.id);
            if (updErr) {
                console.warn(`[price-watcher] ai_entry_setups confirm update warning (${symbol}): ${sanitizeLogMessage(updErr.message)}`);
            }

            // Insert into trading_signals with deterministic dedupe_key based on setup id
            const dedupeKey = `ai_setup_${setup.id}_${confirmationOutcome.decision}`;
            const fingerprint = buildSetupFingerprint({
                exchange: "BINANCE_FUTURES",
                symbol,
                entryTimeframe: "15m",
                direction: confirmationOutcome.decision,
                strategyId: "ZONE",
                confirmationCandleTimeMs: nowMs,
                structuralSetupId: setup.id
            });
            const { data: insertedSignals, error: sigErr } = await supabase.from("trading_signals").upsert({
                symbol,
                direction: confirmationOutcome.decision,
                entry_timeframe: "15m",
                entry_price: confirmationOutcome.executionPrice,
                entry_zone_low: setup.entry_zone_low,
                entry_zone_high: setup.entry_zone_high,
                stop_loss: confirmationOutcome.stopLoss,
                tp1: confirmationOutcome.tp1,
                tp2: confirmationOutcome.tp2,
                tp3: confirmationOutcome.tp3,
                net_rr_tp1: confirmationOutcome.netRr,
                confidence_score: 85,
                signal_quality: "INSTITUTIONAL_AI_CONFIRMED",
                regime: "TREND_ZONE_CONFIRMED",
                engine_version: "v4-gemini-chief-trader",
                signal_reason: confirmationOutcome.reason,
                invalidation_condition: `Close beyond ${confirmationOutcome.stopLoss}`,
                score_summary: `12-Gate Confirmation: ${confirmationOutcome.audit.passedCheckCount}/12 passed`,
                ai_decision_status: "AI APPROVED",
                ai_final_decision: "TRADE",
                candle_confirmation_time_ms: nowMs,
                expires_at_ms: nowMs + 4 * 15 * 60 * 1000,
                lifecycle_status: "ACTIVE",
                setup_fingerprint: fingerprint,
                last_monitored_at: nowIso,
                monitoring_status: "MONITORING_HEALTHY",
                dedupe_key: dedupeKey
            }, { onConflict: "dedupe_key", ignoreDuplicates: true }).select("signal_id");

            if (sigErr) {
                console.error(`[price-watcher] trading_signals upsert error (${symbol}): ${sanitizeLogMessage(sigErr.message)}`);
            } else if (Array.isArray(insertedSignals) && insertedSignals.length > 0) {
                const signalIds = insertedSignals.map((s: any) => s.signal_id).filter(Boolean);
                const { data: outboxCount, error: enqErr } = await supabase.rpc("enqueue_signal_outbox_events", {
                    p_signal_ids: signalIds
                });
                if (enqErr) {
                    console.error(`[price-watcher] enqueue_signal_outbox_events error (${symbol}): ${sanitizeLogMessage(enqErr.message)}`);
                } else {
                    result.outboxEnqueuedCount += Number(outboxCount ?? 0);
                }

                const envGet = (k: string): string | undefined => {
                    try {
                        return (globalThis as any).Deno?.env?.get?.(k);
                    } catch {
                        return undefined;
                    }
                };
                const supabaseUrl = (envGet("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
                const supabaseServiceKey = (envGet("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
                if (supabaseUrl && supabaseServiceKey && signalIds.length > 0) {
                    try {
                        const fcmResp = await fetch(`${supabaseUrl}/functions/v1/fcm-notifier`, {
                            method: "POST",
                            headers: buildInternalServiceHeaders(supabaseServiceKey, requestId),
                            body: JSON.stringify({ signalIds }),
                            signal: AbortSignal.timeout(8000)
                        });
                        if (!fcmResp.ok) {
                            const fcmBody = await fcmResp.text().catch(() => "");
                            console.error(`[price-watcher] fcm-notifier HTTP ${fcmResp.status}: ${sanitizeLogMessage(fcmBody)}`);
                        } else {
                            await fcmResp.body?.cancel?.();
                        }
                    } catch (fcmErr) {
                        console.error(`[price-watcher] fcm-notifier fetch error: ${sanitizeLogMessage(fcmErr)}`);
                    }
                }
            }
        } else if (confirmationOutcome.decision === "WAIT") {
            result.waitingCount++;
            await supabase.from("ai_entry_setups").update({
                setup_status: "WATCHING_ZONE",
                status_reason: confirmationOutcome.reason,
                updated_at: new Date(nowMs).toISOString()
            }).eq("id", setup.id);
        } else if (confirmationOutcome.decision === "REJECT_SETUP") {
            result.rejectedCount++;
            await supabase.from("ai_entry_setups").update({
                setup_status: "REJECTED",
                status_reason: confirmationOutcome.reason,
                updated_at: new Date(nowMs).toISOString()
            }).eq("id", setup.id);
        } else if (confirmationOutcome.decision === "INVALIDATE_SETUP") {
            result.invalidatedCount++;
            await supabase.from("ai_entry_setups").update({
                setup_status: "INVALIDATED",
                status_reason: confirmationOutcome.reason,
                updated_at: new Date(nowMs).toISOString()
            }).eq("id", setup.id);
        }
    }

    return result;
}
