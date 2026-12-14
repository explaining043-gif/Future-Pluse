import type {
    InstitutionalAiAnalysisResult,
    InstitutionalMarketSnapshot
} from "./institutionalGeminiSchemas.ts";
import { INSTITUTIONAL_PROMPT_VERSION } from "./institutionalGeminiPrompts.ts";

export interface CachedInstitutionalAiEntry {
    featureHash: string;
    symbol: string;
    modelUsed: string;
    result: InstitutionalAiAnalysisResult;
    promptTokens: number;
    outputTokens: number;
    createdAtMs: number;
    expiresAtMs: number;
}

export interface InstitutionalAiCacheRepo {
    getCached(featureHash: string, nowMs: number): Promise<CachedInstitutionalAiEntry | null>;
    saveCached(entry: CachedInstitutionalAiEntry): Promise<void>;
}

export function buildFeatureHashPayload(snapshot: InstitutionalMarketSnapshot) {
    return {
        promptVersion: INSTITUTIONAL_PROMPT_VERSION,
        symbol: snapshot.identification.symbol,
        timeframe: snapshot.identification.entryTimeframe,
        candleCloseTimestamp: snapshot.identification.dataTimestampMs,
        marketStructureVersion: "ms-v1.1-causal",
        historicalEvidenceVersion: snapshot.historicalEvidence?.evidenceVersion ?? "hist-none",
        candleTimestamps: snapshot.candles.timeframeTimestampsMs,
        indicators: {
            d1: snapshot.indicators["1d"]
                ? {
                    bias: snapshot.indicators["1d"].trendBias,
                    ms: snapshot.indicators["1d"].marketStructure,
                    rsi: Math.round(snapshot.indicators["1d"].rsi14),
                    adx: Math.round(snapshot.indicators["1d"].adx14)
                }
                : null,
            h4: snapshot.indicators["4h"]
                ? {
                    bias: snapshot.indicators["4h"].trendBias,
                    ms: snapshot.indicators["4h"].marketStructure,
                    rsi: Math.round(snapshot.indicators["4h"].rsi14),
                    adx: Math.round(snapshot.indicators["4h"].adx14)
                }
                : null,
            h1: snapshot.indicators["1h"]
                ? {
                    bias: snapshot.indicators["1h"].trendBias,
                    ms: snapshot.indicators["1h"].marketStructure,
                    rsi: Math.round(snapshot.indicators["1h"].rsi14),
                    macdSign: Math.sign(snapshot.indicators["1h"].macdHist)
                }
                : null,
            m15: snapshot.indicators["15m"]
                ? {
                    close: snapshot.indicators["15m"].closePrice,
                    bias: snapshot.indicators["15m"].trendBias,
                    ms: snapshot.indicators["15m"].marketStructure,
                    rsi: Number(snapshot.indicators["15m"].rsi14.toFixed(1)),
                    macd: Number(snapshot.indicators["15m"].macdHist.toFixed(5)),
                    adx: Number(snapshot.indicators["15m"].adx14.toFixed(1)),
                    atr: Number(snapshot.indicators["15m"].atr14.toFixed(5)),
                    volRatio: Number(snapshot.indicators["15m"].volumeRatio.toFixed(2))
                }
                : null
        },
        structure: {
            state15m: snapshot.structure.state15m,
            latestBos: snapshot.structure.latestBos,
            latestChoch: snapshot.structure.latestChoch,
            lastSwingHigh: snapshot.structure.lastSwingHigh,
            lastSwingLow: snapshot.structure.lastSwingLow,
            mtfOverallBias: snapshot.structure.mtfOverallBias,
            mtfAlignmentScore: snapshot.structure.mtfAlignmentScore
        },
        elliottWave: {
            validity: snapshot.elliottWave.validityState,
            primaryId: snapshot.elliottWave.primaryCount?.id ?? null,
            wave: snapshot.elliottWave.primaryCount?.currentWaveLabel ?? null,
            waveScore: snapshot.elliottWave.primaryCount?.waveScore ?? null,
            invalidation: snapshot.elliottWave.primaryCount?.invalidationLevel ?? null,
            altId: snapshot.elliottWave.alternativeCounts[0]?.id ?? null
        },
        reversal: {
            lifecycle: snapshot.reversal.lifecycleState,
            direction: snapshot.reversal.reversalDirection,
            riskScore: snapshot.reversal.reversalRiskScore,
            invalidated: snapshot.reversal.invalidationTriggered
        },
        smartEntry: {
            timing: snapshot.smartEntry.timingState,
            zoneLow: snapshot.smartEntry.entryZoneLow,
            zoneHigh: snapshot.smartEntry.entryZoneHigh,
            distAtr: snapshot.smartEntry.distanceFromEma21Atr,
            overextended: snapshot.smartEntry.isOverextended
        },
        risk: {
            direction: snapshot.risk.proposedDirection,
            entry: snapshot.risk.proposedEntry,
            sl: snapshot.risk.stopLoss,
            tp1: snapshot.risk.tp1,
            tp2: snapshot.risk.tp2,
            rr2: snapshot.risk.netRrTp2,
            obstacleOk: snapshot.risk.structuralObstaclePassed
        },
        deterministic: {
            allGatesPassed: snapshot.deterministicDecision.allGatesPassed,
            score: snapshot.deterministicDecision.quantitativeScore,
            regime: snapshot.deterministicDecision.regime
        },
        historicalEvidence: snapshot.historicalEvidence
            ? {
                version: snapshot.historicalEvidence.evidenceVersion,
                reliability: snapshot.historicalEvidence.reliability,
                sampleSize: snapshot.historicalEvidence.sampleSize,
                insufficientData: snapshot.historicalEvidence.insufficientData,
                scoreAdjustment: snapshot.historicalEvidence.scoreAdjustment,
                riskCautionFlag: snapshot.historicalEvidence.riskCautionFlag
            }
            : null
    };
}

export async function computeInstitutionalFeatureHash(snapshot: InstitutionalMarketSnapshot): Promise<string> {
    const payload = buildFeatureHashPayload(snapshot);
    const encoded = new TextEncoder().encode(JSON.stringify(payload));
    const digest = await crypto.subtle.digest("SHA-256", encoded);
    return Array.from(new Uint8Array(digest))
        .map((b) => b.toString(16).padStart(2, "0"))
        .join("");
}

export function createSupabaseInstitutionalCacheRepo(supabase: any): InstitutionalAiCacheRepo {
    return {
        async getCached(featureHash: string, nowMs: number): Promise<CachedInstitutionalAiEntry | null> {
            const nowIso = new Date(nowMs).toISOString();
            const { data } = await supabase
                .from("institutional_ai_cache")
                .select("feature_hash, symbol, model_used, result_json, prompt_tokens, output_tokens, created_at, expires_at")
                .eq("feature_hash", featureHash)
                .gt("expires_at", nowIso)
                .maybeSingle();

            if (!data || !data.result_json) return null;
            return {
                featureHash: String(data.feature_hash),
                symbol: String(data.symbol),
                modelUsed: String(data.model_used),
                result: data.result_json as InstitutionalAiAnalysisResult,
                promptTokens: Number(data.prompt_tokens ?? 0),
                outputTokens: Number(data.output_tokens ?? 0),
                createdAtMs: data.created_at ? Date.parse(data.created_at) : nowMs,
                expiresAtMs: data.expires_at ? Date.parse(data.expires_at) : nowMs
            };
        },
        async saveCached(entry: CachedInstitutionalAiEntry): Promise<void> {
            await supabase
                .from("institutional_ai_cache")
                .upsert({
                    feature_hash: entry.featureHash,
                    symbol: entry.symbol,
                    prompt_version: INSTITUTIONAL_PROMPT_VERSION,
                    model_used: entry.modelUsed,
                    result_json: entry.result,
                    prompt_tokens: entry.promptTokens,
                    output_tokens: entry.outputTokens,
                    expires_at: new Date(entry.expiresAtMs).toISOString()
                }, { onConflict: "feature_hash" });
        }
    };
}
