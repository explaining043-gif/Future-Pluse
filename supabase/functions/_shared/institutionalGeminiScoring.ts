import type { CloudAnalysisResult } from "./mtfEngine.ts";
import type {
    AiDisplayStatus,
    CloudInstitutionalAiSummary,
    InstitutionalAiAnalysisResult,
    InstitutionalAiExecutionStatus,
    InstitutionalFinalDecision,
    InstitutionalMarketSnapshot,
    QuantitativeStatus
} from "./institutionalGeminiSchemas.ts";
import { INSTITUTIONAL_PROMPT_VERSION } from "./institutionalGeminiPrompts.ts";
import { SmartEntryTimingState } from "./smartEntry.ts";

export interface InstitutionalDecisionValidation {
    finalDecision: InstitutionalFinalDecision;
    aiDisplayStatus: AiDisplayStatus;
    aiApprovedTrade: boolean;
    quantitativeGatesPassed: boolean;
    fallbackQuantEligible: boolean;
    reasonCodes: string[];
    explanation: string;
}

/**
 * Independent InstitutionalDecisionValidator combining quantitative hard gates,
 * Smart Entry protection, Reversal protection, SL/RR bounds, and validated Gemini output.
 *
 * Invariants:
 * - AI can NEVER override failed quantitative safety gates or fabricate a trade.
 * - AI CAN downgrade an otherwise passing quantitative setup to WAIT or REJECT.
 * - Missing/malformed/stale AI output is never interpreted as AI_APPROVED.
 */
export function evaluateInstitutionalDecision(params: {
    analysis: CloudAnalysisResult;
    snapshot: InstitutionalMarketSnapshot | null;
    aiResult: InstitutionalAiAnalysisResult | null;
    aiExecutionStatus: InstitutionalAiExecutionStatus;
    quantitativeStatus: QuantitativeStatus;
    nowMs?: number;
    malformedResponseError?: string | null;
}): InstitutionalDecisionValidation {
    const {
        analysis,
        snapshot,
        aiResult,
        aiExecutionStatus,
        quantitativeStatus,
        malformedResponseError = null
    } = params;

    const reasons: string[] = [];

    // 1. Data quality & closed-candle validation
    const gate1Ok = analysis.gates?.[0]?.passed === true;
    if (
        quantitativeStatus !== "QUANTITATIVE_ANALYSIS_COMPLETE" ||
        !gate1Ok ||
        !snapshot ||
        analysis.regime === "INSUFFICIENT_DATA"
    ) {
        reasons.push("MISSING_OR_STALE_MARKET_DATA");
        return {
            finalDecision: "INSUFFICIENT_DATA",
            aiDisplayStatus: aiExecutionStatus === "UNAVAILABLE" ? "AI UNAVAILABLE" : "AI NOT REVIEWED",
            aiApprovedTrade: false,
            quantitativeGatesPassed: false,
            fallbackQuantEligible: false,
            reasonCodes: reasons,
            explanation: analysis.rejectionReasons[0] ?? "Required closed candles or indicators missing/stale"
        };
    }

    const quantTradeEligible = analysis.allGatesPassed && analysis.decision !== "NO_TRADE";
    const slGatePassed = analysis.gates?.find((g) => g.gateNumber === 8)?.passed === true;
    const rrGatePassed = analysis.gates?.find((g) => g.gateNumber === 9)?.passed === true;
    const reversalInvalidated = Boolean(analysis.trendReversal?.invalidationTriggered || analysis.trendReversal?.confirmedReversal);
    const waveBlocked = Boolean(analysis.elliottWave?.signalImpact?.waveBlocksSignal);
    const smartEntryState = analysis.smartEntryTiming?.timingState ?? SmartEntryTimingState.NO_TRADE;
    const isOverextended = Boolean(analysis.smartEntryTiming?.isOverextended);
    const hardStructuralReject = !slGatePassed || !rrGatePassed || reversalInvalidated || waveBlocked || !quantTradeEligible;

    // 2. If Gemini returned malformed JSON during an active attempt
    if (malformedResponseError) {
        reasons.push("GEMINI_MALFORMED_RESPONSE");
        return {
            finalDecision: "INSUFFICIENT_DATA",
            aiDisplayStatus: "AI UNAVAILABLE",
            aiApprovedTrade: false,
            quantitativeGatesPassed: quantTradeEligible,
            fallbackQuantEligible: quantTradeEligible,
            reasonCodes: reasons,
            explanation: malformedResponseError
        };
    }

    // 3. When Gemini was NOT completed (quota exhausted, API down, disabled, or not shortlisted)
    if (!aiResult) {
        const displayStatus: AiDisplayStatus =
            aiExecutionStatus === "QUOTA_LIMITED" || aiExecutionStatus === "UNAVAILABLE"
                ? "AI UNAVAILABLE"
                : "AI NOT REVIEWED";

        if (!quantTradeEligible) {
            const isWaiting =
                analysis.finalOutcome === "WAIT" ||
                ((smartEntryState === SmartEntryTimingState.WAIT_PULLBACK ||
                    smartEntryState === SmartEntryTimingState.WAIT_CONFIRMATION) &&
                    !reversalInvalidated &&
                    !waveBlocked);
            return {
                finalDecision: isWaiting ? "WAIT" : "REJECT",
                aiDisplayStatus: displayStatus,
                aiApprovedTrade: false,
                quantitativeGatesPassed: false,
                fallbackQuantEligible: false,
                reasonCodes: [isWaiting ? "QUANT_WAIT_ENTRY_TIMING" : "QUANT_HARD_GATES_FAILED"],
                explanation: analysis.waitCondition ?? analysis.signalReason
            };
        }

        return {
            finalDecision: "WAIT",
            aiDisplayStatus: displayStatus,
            aiApprovedTrade: false,
            quantitativeGatesPassed: true,
            fallbackQuantEligible: true,
            reasonCodes: [aiExecutionStatus === "QUOTA_LIMITED" ? "AI_QUOTA_LIMITED" : "AI_UNAVAILABLE_FALLBACK"],
            explanation: `Adaptive Quantitative setup ready (${analysis.decision}), but Gemini review is ${aiExecutionStatus}`
        };
    }

    // 4. Gemini DID return a validated InstitutionalAiAnalysisResult
    if (aiResult.data_quality === "INSUFFICIENT") {
        reasons.push("AI_REPORTED_INSUFFICIENT_DATA", ...aiResult.reason_codes);
        return {
            finalDecision: "INSUFFICIENT_DATA",
            aiDisplayStatus: "AI UNAVAILABLE",
            aiApprovedTrade: false,
            quantitativeGatesPassed: quantTradeEligible,
            fallbackQuantEligible: false,
            reasonCodes: Array.from(new Set(reasons)),
            explanation: aiResult.explanation
        };
    }

    // Hard safety gates cannot be bypassed by Gemini APPROVE
    if (hardStructuralReject) {
        const adaptiveMtfReady = analysis.adaptiveReport
            ? (analysis.adaptiveReport.mtfAssessment.allowsCandidate && !analysis.adaptiveReport.mtfAssessment.conflictBlocksStrategy)
            : true;
        const isTimingWaitOnly =
            !quantTradeEligible &&
            !reversalInvalidated &&
            !waveBlocked &&
            (analysis.finalOutcome === "WAIT" ||
                (slGatePassed &&
                    rrGatePassed &&
                    adaptiveMtfReady &&
                    (smartEntryState === SmartEntryTimingState.WAIT_PULLBACK ||
                        smartEntryState === SmartEntryTimingState.WAIT_CONFIRMATION ||
                        aiResult.final_decision === "WAIT")));

        reasons.push("HARD_QUANT_SAFETY_GATE_BLOCKED", ...aiResult.reason_codes);
        const mappedDecision: InstitutionalFinalDecision =
            aiResult.final_decision === "REJECT"
                ? "REJECT"
                : isTimingWaitOnly
                ? "WAIT"
                : "REJECT";
        const displayStatus: AiDisplayStatus = mappedDecision === "WAIT" ? "AI WAITING" : "AI REJECTED";

        return {
            finalDecision: mappedDecision,
            aiDisplayStatus: displayStatus,
            aiApprovedTrade: false,
            quantitativeGatesPassed: false,
            fallbackQuantEligible: false,
            reasonCodes: Array.from(new Set(reasons)),
            explanation:
                aiResult.final_decision === "APPROVE"
                    ? `Quantitative safety gate vetoed AI approval: ${analysis.rejectionReasons[0] ?? analysis.signalReason}`
                    : aiResult.explanation
        };
    }

    // Directional conflict check between candidate direction & AI reversal/exhaustion
    const candidateIsLong = analysis.decision === "CONFIRMED_LONG";
    const opposingCriticalReversal =
        aiResult.reversal_assessment.risk === "CRITICAL" &&
        ((candidateIsLong && aiResult.reversal_assessment.direction === "BEARISH") ||
            (!candidateIsLong && aiResult.reversal_assessment.direction === "BULLISH"));

    if (aiResult.final_decision === "REJECT" || opposingCriticalReversal) {
        reasons.push("AI_REJECTED_SETUP", ...aiResult.reason_codes);
        return {
            finalDecision: "REJECT",
            aiDisplayStatus: "AI REJECTED",
            aiApprovedTrade: false,
            quantitativeGatesPassed: true,
            fallbackQuantEligible: false,
            reasonCodes: Array.from(new Set(reasons)),
            explanation: aiResult.explanation
        };
    }

    const adaptiveContinuationBlocked =
        Boolean(analysis.adaptiveReport?.lifecycleReport?.blocksNewContinuation) &&
        (analysis.adaptiveReport?.selectedStrategy === "BULLISH_TREND_FOLLOWING" ||
            analysis.adaptiveReport?.selectedStrategy === "BEARISH_TREND_FOLLOWING");

    const lateOrExhausted =
        adaptiveContinuationBlocked ||
        aiResult.trend_maturity === "EXHAUSTED_TREND" ||
        aiResult.trend_maturity === "REVERSAL_CONFIRMED" ||
        aiResult.entry_assessment.timing === "OVEREXTENDED" ||
        (aiResult.entry_assessment.timing === "LATE" && aiResult.trend_exhaustion.detected) ||
        aiResult.entry_assessment.preferred_action === "WAIT_FOR_PULLBACK" ||
        aiResult.entry_assessment.preferred_action === "WAIT_FOR_CONFIRMATION" ||
        isOverextended;

    if (
        aiResult.final_decision === "WAIT" ||
        aiResult.final_decision === "INSUFFICIENT_DATA" ||
        aiResult.entry_assessment.preferred_action === "NO_TRADE" ||
        lateOrExhausted ||
        !aiResult.elliott_assessment.invalidation_respected
    ) {
        reasons.push("AI_WAIT_PROTECTION", ...aiResult.reason_codes);
        return {
            finalDecision: "WAIT",
            aiDisplayStatus: "AI WAITING",
            aiApprovedTrade: false,
            quantitativeGatesPassed: true,
            fallbackQuantEligible: false,
            reasonCodes: Array.from(new Set(reasons)),
            explanation: aiResult.explanation
        };
    }

    // All deterministic hard gates + Smart Entry + SL/RR + Validated Gemini APPROVE passed
    return {
        finalDecision: "TRADE",
        aiDisplayStatus: "AI APPROVED",
        aiApprovedTrade: true,
        quantitativeGatesPassed: true,
        fallbackQuantEligible: true,
        reasonCodes: Array.from(new Set(["AI_INSTITUTIONAL_APPROVED", ...aiResult.reason_codes])),
        explanation: aiResult.explanation
    };
}

export function toCloudInstitutionalAiSummary(params: {
    analysis: CloudAnalysisResult;
    aiExecutionStatus: InstitutionalAiExecutionStatus;
    quantitativeStatus: QuantitativeStatus;
    aiResult: InstitutionalAiAnalysisResult | null;
    validation: InstitutionalDecisionValidation;
    featureHash: string | null;
    cacheHit: boolean;
    promptTokens: number;
    outputTokens: number;
    modelUsed: string | null;
    nowMs: number;
}): CloudInstitutionalAiSummary {
    const {
        analysis,
        aiExecutionStatus,
        quantitativeStatus,
        aiResult,
        validation,
        featureHash,
        cacheHit,
        promptTokens,
        outputTokens,
        modelUsed,
        nowMs
    } = params;

    return {
        symbol: analysis.symbol,
        ai_execution_status: aiExecutionStatus,
        quantitative_status: quantitativeStatus,
        ai_display_status: validation.aiDisplayStatus,
        final_decision: validation.finalDecision,
        gemini_decision: aiResult?.final_decision ?? "NONE",
        market_bias: aiResult?.market_bias ?? null,
        trend_maturity: aiResult?.trend_maturity ?? null,
        market_regime: aiResult?.market_regime ?? analysis.regime,
        mtf_alignment: aiResult?.mtf_assessment.alignment ?? null,
        mtf_assessment: aiResult
            ? {
                daily: aiResult.mtf_assessment.daily,
                four_hour: aiResult.mtf_assessment.four_hour,
                one_hour: aiResult.mtf_assessment.one_hour,
                fifteen_minute: aiResult.mtf_assessment.fifteen_minute
            }
            : null,
        entry_timing: aiResult?.entry_assessment.timing ?? null,
        entry_quality: aiResult?.entry_assessment.entry_quality ?? null,
        preferred_action: aiResult?.entry_assessment.preferred_action ?? null,
        reversal_risk: aiResult?.reversal_assessment.risk ?? null,
        reversal_direction: aiResult?.reversal_assessment.direction ?? null,
        trend_exhaustion_detected: aiResult?.trend_exhaustion.detected ?? null,
        bullish_scenario: aiResult
            ? `${aiResult.bullish_case.strength}: ${aiResult.bullish_case.evidence.join(" | ")}`
            : null,
        bearish_scenario: aiResult
            ? `${aiResult.bearish_case.strength}: ${aiResult.bearish_case.evidence.join(" | ")}`
            : null,
        primary_scenario: aiResult?.primary_scenario ?? null,
        alternative_scenario: aiResult?.alternative_scenario ?? null,
        counter_argument: aiResult
            ? `${aiResult.counter_argument.strongest_opposing_evidence.join(" | ")} (Invalidation: ${aiResult.counter_argument.thesis_failure_condition})`
            : null,
        reasoning: aiResult?.explanation ?? validation.explanation,
        reason_codes: validation.reasonCodes,
        model_used: modelUsed,
        prompt_version: INSTITUTIONAL_PROMPT_VERSION,
        feature_hash: featureHash,
        cache_hit: cacheHit,
        prompt_tokens: promptTokens,
        output_tokens: outputTokens,
        candle_confirmation_time_ms: analysis.candleConfirmationTime,
        analyzed_at_ms: nowMs
    };
}
