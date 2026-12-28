/**
 * Autonomous Cloud Price Watcher for FuturePlus Institutional AI Trader.
 * Monitors active predictive entry zones, detects zone arrival and invalidation,
 * triggers Gemini re-analysis and fresh confirmation, and transitions state safely.
 */

import { buildInternalServiceHeaders } from "./auth.ts";
import { fetchBinanceKlines, fetchBinanceMarkPrice } from "./binance.ts";
import { evaluateZoneConfirmation, type ZoneConfirmationOutcome } from "./geminiConfirmationEngine.ts";
import type { PredictiveEntryZone } from "./geminiChiefTrader.ts";
import { sanitizeLogMessage } from "./logger.ts";
import { evaluateCloudSymbolWithCache } from "./mtfEngine.ts";
import { buildSetupFingerprint } from "./signalLifecycle.ts";
import {
    ATLAS_CONFIG_VERSION,
    ATLAS_ENGINE_ID,
    ATLAS_ENGINE_VERSION,
    resolveActiveEngineGroups
} from "./engineRouter.ts";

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
        .limit(20);

    if (error) {
        throw new Error(`Failed to load active ai_entry_setups: ${error.message}`);
    }
    if (!Array.isArray(setups) || setups.length === 0) {
        return result;
    }

    // Load active trading_signals for candidate symbols once so Canonical Signal Lock prevents duplicates/conflicts
    const setupSymbols = [...new Set((setups as ActiveSetupRow[]).map((s) => s.symbol))];
    const { data: activeSigRows } = await supabase
        .from("trading_signals")
        .select("symbol")
        .in("symbol", setupSymbols)
        .in("lifecycle_status", ["ACTIVE", "WARNING", "TP1_HIT", "TP2_HIT"]);
    const activeSymbolSet = new Set<string>((activeSigRows ?? []).map((r: any) => String(r.symbol)));

    // Active-Engine-Driven check: skip ATLAS zone confirmation publishing when no active user runs ATLAS
    const engineGroups = await resolveActiveEngineGroups(supabase);
    if (!engineGroups.hasAtlasUsers) {
        return result;
    }
    const atlasJob = engineGroups.engineJobs.find((j) => j.engine_id === "ATLAS");
    const atlasSelectionRevision = atlasJob?.selection_revision ?? 1;

    result.scannedCount = setups.length;

    // 2. Process each setup
    for (const setup of setups as ActiveSetupRow[]) {
        const symbol = setup.symbol;
        const direction = setup.direction;
        const isLong = direction === "LONG";

        if (activeSymbolSet.has(symbol)) {
            continue;
        }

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
            // Mandatory 4-TF quantitative verification so price-watcher NEVER emits counter-trend 15m-only signals
            let mtfAnalysis: ReturnType<typeof evaluateCloudSymbolWithCache> | null = null;
            let mtfAligned = false;
            let mtfBlockReason = "4-TF MTF verification unavailable";
            try {
                const [c15m, c1h, c4h, c1d] = await Promise.all([
                    fetchBinanceKlines(symbol, "15m", 250),
                    fetchBinanceKlines(symbol, "1h", 250),
                    fetchBinanceKlines(symbol, "4h", 250),
                    fetchBinanceKlines(symbol, "1d", 100)
                ]);
                mtfAnalysis = evaluateCloudSymbolWithCache(
                    symbol,
                    c15m,
                    {
                        "1h": { kind: "candles", candles: c1h },
                        "4h": { kind: "candles", candles: c4h },
                        "1d": { kind: "candles", candles: c1d }
                    },
                    null,
                    nowMs,
                    false,
                    null,
                    "BINANCE_FUTURES"
                );
                const dataOk = mtfAnalysis.gates[0]?.passed === true;
                const mtfAssess = mtfAnalysis.adaptiveReport?.mtfAssessment;
                const mtfBlocks = Boolean(mtfAssess?.blocksSignal) || mtfAssess?.mode === "CONFLICTING";
                const h1Bias = String(mtfAnalysis.tfSnapshots["1h"]?.trendBias ?? "NEUTRAL");
                const h4Bias = String(mtfAnalysis.tfSnapshots["4h"]?.trendBias ?? "NEUTRAL");
                const htfOpposes = isLong
                    ? (h4Bias.includes("BEARISH") || h1Bias === "STRONG_BEARISH")
                    : (h4Bias.includes("BULLISH") || h1Bias === "STRONG_BULLISH");
                const expectedCandDir = isLong ? "CONFIRMED_LONG" : "CONFIRMED_SHORT";
                const dirMatches =
                    mtfAnalysis.decision === expectedCandDir ||
                    (mtfAnalysis.adaptiveReport?.candidateDirection === expectedCandDir && !mtfBlocks && !htfOpposes);

                if (!dataOk) {
                    mtfBlockReason = mtfAnalysis.rejectionReasons[0] ?? "4-TF market data invalid/stale";
                } else if (mtfBlocks || htfOpposes) {
                    mtfBlockReason = `4-TF MTF conflict (${mtfAssess?.mode ?? "HTF_OPPOSED"}: 1h=${h1Bias}, 4h=${h4Bias})`;
                } else if (!dirMatches) {
                    mtfBlockReason = `4-TF directional thesis shifted away from ${direction}`;
                } else if (mtfAnalysis.confluenceScore < 75) {
                    mtfBlockReason = `4-TF confluence score ${mtfAnalysis.confluenceScore}/100 below 75`;
                } else {
                    mtfAligned = true;
                }
            } catch (mtfErr) {
                mtfBlockReason = `4-TF fetch failed: ${sanitizeLogMessage(mtfErr)}`;
            }

            if (!mtfAligned || !mtfAnalysis) {
                result.rejectedCount++;
                await supabase.from("ai_entry_setups").update({
                    setup_status: "REJECTED",
                    status_reason: `Blocked by 4-TF alignment filter: ${mtfBlockReason}`,
                    updated_at: nowIso
                }).eq("id", setup.id);
                continue;
            }

            const canonicalDirection = isLong ? "CONFIRMED_LONG" : "CONFIRMED_SHORT";
            const confirmedStatus = canonicalDirection;
            const realScore = Math.max(75, Math.min(98, Math.round(mtfAnalysis.confluenceScore)));
            const confirmCandleTimeMs = mtfAnalysis.candleConfirmationTime || nowMs;
            result.confirmedTradesCount++;
            activeSymbolSet.add(symbol);

            // Update setup status to CONFIRMED
            const { error: updErr } = await supabase.from("ai_entry_setups").update({
                setup_status: confirmedStatus,
                status_reason: `${confirmationOutcome.reason} | ${mtfAnalysis.timeframeSummary}`,
                confirmed_at: nowIso,
                updated_at: nowIso
            }).eq("id", setup.id);
            if (updErr) {
                console.warn(`[price-watcher] ai_entry_setups confirm update warning (${symbol}): ${sanitizeLogMessage(updErr.message)}`);
            }

            // Insert into trading_signals with canonical CONFIRMED_LONG/CONFIRMED_SHORT and 6-hour lifespan
            const dedupeKey = `${symbol}_15m_${canonicalDirection}_${confirmCandleTimeMs}`;
            const fingerprint = buildSetupFingerprint({
                exchange: "BINANCE_FUTURES",
                symbol,
                entryTimeframe: "15m",
                direction: canonicalDirection,
                strategyId: mtfAnalysis.adaptiveReport?.selectedStrategy ?? "ZONE",
                confirmationCandleTimeMs: confirmCandleTimeMs,
                structuralSetupId: setup.id
            });
            const { data: insertedSignals, error: sigErr } = await supabase.from("trading_signals").upsert({
                symbol,
                direction: canonicalDirection,
                entry_timeframe: "15m",
                entry_price: confirmationOutcome.executionPrice,
                entry_zone_low: setup.entry_zone_low,
                entry_zone_high: setup.entry_zone_high,
                stop_loss: confirmationOutcome.stopLoss,
                tp1: confirmationOutcome.tp1,
                tp2: confirmationOutcome.tp2,
                tp3: confirmationOutcome.tp3,
                net_rr_tp1: confirmationOutcome.netRr,
                confidence_score: realScore,
                signal_quality: realScore >= 86 ? "ELITE" : "HIGH",
                regime: mtfAnalysis.regime || "TREND_ZONE_CONFIRMED",
                engine_id: ATLAS_ENGINE_ID,
                engine_version: ATLAS_ENGINE_VERSION,
                configuration_version: ATLAS_CONFIG_VERSION,
                selection_revision: atlasSelectionRevision,
                signal_reason: `${confirmationOutcome.reason} (${mtfAnalysis.timeframeSummary})`,
                invalidation_condition: `Close beyond ${confirmationOutcome.stopLoss}`,
                score_summary: `4-TF + 12-Gate Zone (${confirmationOutcome.audit.passedCheckCount}/12, MTF ${realScore}/100)`,
                timeframe_summary: {
                    summary: mtfAnalysis.timeframeSummary,
                    snapshots: mtfAnalysis.tfSnapshots,
                    adaptive: mtfAnalysis.institutionalContext?.adaptiveIntelligence ?? null
                },
                ai_decision_status: "AI APPROVED",
                ai_final_decision: "TRADE",
                candle_confirmation_time_ms: confirmCandleTimeMs,
                expires_at_ms: confirmCandleTimeMs + 6 * 60 * 60 * 1000,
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
                        const d = (globalThis as any).Deno?.env?.get?.(k);
                        if (d !== undefined && d !== null) return String(d);
                    } catch {
                        // Ignore
                    }
                    try {
                        const p = (globalThis as any).process?.env?.[k];
                        if (p !== undefined && p !== null) return String(p);
                    } catch {
                        // Ignore
                    }
                    return undefined;
                };
                const supabaseUrl = (envGet("SUPABASE_URL") ?? (supabase as any)?.baseUrl ?? "").trim().replace(/\/+$/, "");
                const supabaseServiceKey = (envGet("SUPABASE_SERVICE_ROLE_KEY") ?? (supabase as any)?.serviceKey ?? "").trim();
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
