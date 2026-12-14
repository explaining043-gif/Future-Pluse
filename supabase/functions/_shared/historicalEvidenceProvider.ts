import {
    HistoricalReliabilityLevel,
    type HistoricalEvidenceImpact,
    type HistoricalIntelligenceReport
} from "./historicalIntelligenceModels.ts";

/**
 * Converts a verified HistoricalIntelligenceReport into a bounded, explainable modifier
 * for the Adaptive Trend Intelligence engine without ever overriding hard safety gates
 * or MTF role hierarchy.
 */
export class HistoricalEvidenceProvider {
    static evaluateImpact(
        report: HistoricalIntelligenceReport | null | undefined,
        candidateIsShort: boolean,
        maxScoreAdjust: number = 6.0,
        maxConfidenceAdjust: number = 5
    ): HistoricalEvidenceImpact {
        if (!report || report.evidenceReliability === HistoricalReliabilityLevel.INSUFFICIENT_DATA) {
            return HistoricalEvidenceProvider.unavailableImpact(
                "Historical evidence unavailable or insufficient — zero adjustment applied."
            );
        }

        const sim = report.patternSimilarity;
        const out = report.outcomeValidation ?? null;
        const simAvailable = !(sim.insufficientData ?? false) &&
            sim.evidenceReliability !== HistoricalReliabilityLevel.INSUFFICIENT_DATA &&
            sim.sampleSize > 0;
        const outAvailable = out !== null && !(out.insufficientData ?? out.totalTradesAnalyzed <= 0) && out.totalTradesAnalyzed > 0;

        if (!simAvailable && !outAvailable) {
            return HistoricalEvidenceProvider.unavailableImpact(
                "Insufficient matched historical setups and trade outcomes — zero adjustment applied."
            );
        }

        let reliabilityWeight = 0;
        if (report.evidenceReliability === HistoricalReliabilityLevel.HIGH) reliabilityWeight = 1.0;
        else if (report.evidenceReliability === HistoricalReliabilityLevel.MEDIUM) reliabilityWeight = 0.65;
        else if (report.evidenceReliability === HistoricalReliabilityLevel.LOW) reliabilityWeight = 0.30;

        const alignedContPct = simAvailable
            ? (candidateIsShort ? sim.bearishContinuationProbabilityPct : sim.bullishContinuationProbabilityPct)
            : 0;
        const opposingContPct = simAvailable
            ? (candidateIsShort ? sim.bullishContinuationProbabilityPct : sim.bearishContinuationProbabilityPct)
            : 0;
        const reversalPct = simAvailable ? sim.reversalProbabilityPct : 0;

        let rawScoreDelta = 0;
        if (simAvailable) {
            const edgeRatio = (alignedContPct - opposingContPct) / 100.0;
            rawScoreDelta += edgeRatio * 3.5;
            if (alignedContPct >= 62 && sim.expectedRewardToRisk >= 1.2) {
                rawScoreDelta += 1.0;
            } else if (reversalPct >= 55) {
                rawScoreDelta -= 1.25;
            }
        }

        const historicalWinRatePct = outAvailable && out ? out.winRatePct : 0;
        if (outAvailable && out) {
            if (out.expectancyR >= 0.35 && out.winRatePct >= 55) rawScoreDelta += 2.25;
            else if (out.expectancyR >= 0.15 && out.winRatePct >= 50) rawScoreDelta += 1.0;
            else if (out.expectancyR <= -0.15 || out.winRatePct < 42) rawScoreDelta -= 2.5;
            else if (out.expectancyR < 0) rawScoreDelta -= 1.0;
        }

        const lifecycle = report.trendLifecycleIntelligence ?? null;
        const highExhaustionRisk = lifecycle !== null &&
            lifecycle.historicalSampleCount >= 4 &&
            lifecycle.exhaustionProgressionProbabilityPct >= 65;
        if (highExhaustionRisk) {
            rawScoreDelta -= 1.0;
        }

        const weightedDelta = Math.max(-maxScoreAdjust, Math.min(maxScoreAdjust, rawScoreDelta * reliabilityWeight));
        const roundedDelta = Math.round(weightedDelta * 100) / 100;
        const confDelta = Math.max(
            -maxConfidenceAdjust,
            Math.min(maxConfidenceAdjust, Math.round((roundedDelta / Math.max(0.01, maxScoreAdjust)) * maxConfidenceAdjust))
        );

        const riskCautionFlag =
            (simAvailable && sim.sampleSize >= 5 && (sim.slHitRatePct >= 55 || reversalPct >= 55)) ||
            (outAvailable && out !== null && (out.maxDrawdownPct >= 25 || out.slHitPct >= 60 || out.expectancyR < 0)) ||
            highExhaustionRisk;

        const sampleSize = outAvailable && out ? Math.max(sim.sampleSize, out.totalTradesAnalyzed) : sim.sampleSize;
        const parts: string[] = [`Historical [${report.evidenceReliability}, n=${sampleSize}]`];
        if (simAvailable) parts.push(`cont=${Math.round(alignedContPct)}%, rev=${Math.round(reversalPct)}%`);
        if (outAvailable && out) {
            parts.push(`OOS/net WR=${Math.round(out.winRatePct)}%, Exp=${out.expectancyR >= 0 ? "+" : ""}${out.expectancyR.toFixed(2)}R`);
        }
        if (riskCautionFlag) parts.push("CAUTION: elevated reversal/drawdown risk");
        parts.push(`adj=${roundedDelta >= 0 ? "+" : ""}${roundedDelta.toFixed(2)} pts`);

        return {
            available: true,
            evidenceReliability: report.evidenceReliability,
            scoreAdjustment: roundedDelta,
            confidenceAdjustment: confDelta,
            riskCautionFlag,
            continuationProbabilityPct: alignedContPct,
            reversalProbabilityPct: reversalPct,
            historicalWinRatePct,
            sampleSize,
            explanation: parts.join(" • ")
        };
    }

    /**
     * Lightweight cached evaluator for cloud scanner workers when full candle history is not loaded.
     */
    static evaluateFromCachedMetrics(params: {
        winRatePct: number;
        expectancyR: number;
        totalTrades: number;
        slHitPct: number;
        maxDrawdownPct: number;
        matchedCount?: number;
        continuationProbPct?: number;
        reversalProbPct?: number;
    }): HistoricalEvidenceImpact {
        const {
            winRatePct,
            expectancyR,
            totalTrades,
            slHitPct,
            maxDrawdownPct,
            matchedCount = 0,
            continuationProbPct = 50,
            reversalProbPct = 0
        } = params;
        if (totalTrades < 80 && matchedCount < 5) {
            return HistoricalEvidenceProvider.unavailableImpact("Cached historical samples insufficient (<80 trades and <5 pattern matches).");
        }
        const reliability: HistoricalReliabilityLevel = totalTrades >= 200
            ? HistoricalReliabilityLevel.HIGH
            : totalTrades >= 80
            ? HistoricalReliabilityLevel.MEDIUM
            : HistoricalReliabilityLevel.LOW;
        const relWeight = reliability === HistoricalReliabilityLevel.HIGH ? 1.0
            : reliability === HistoricalReliabilityLevel.MEDIUM ? 0.65
            : 0.30;

        let rawDelta = 0;
        if (totalTrades >= 80) {
            if (expectancyR >= 0.35 && winRatePct >= 55) rawDelta += 2.25;
            else if (expectancyR >= 0.15 && winRatePct >= 50) rawDelta += 1.0;
            else if (expectancyR <= -0.15 || winRatePct < 42) rawDelta -= 2.5;
            else if (expectancyR < 0) rawDelta -= 1.0;
        }
        if (matchedCount >= 5) {
            rawDelta += ((continuationProbPct - reversalProbPct) / 100) * 2.5;
        }

        const roundedDelta = Math.round(Math.max(-6, Math.min(6, rawDelta * relWeight)) * 100) / 100;
        const confDelta = Math.max(-5, Math.min(5, Math.round((roundedDelta / 6) * 5)));
        const riskCautionFlag = maxDrawdownPct >= 25 || slHitPct >= 60 || expectancyR < 0 || reversalProbPct >= 55;
        const sampleSize = Math.max(totalTrades, matchedCount);

        return {
            available: true,
            evidenceReliability: reliability,
            scoreAdjustment: roundedDelta,
            confidenceAdjustment: confDelta,
            riskCautionFlag,
            continuationProbabilityPct: continuationProbPct,
            reversalProbabilityPct: reversalProbPct,
            historicalWinRatePct: winRatePct,
            sampleSize,
            explanation: `Cached Historical [${reliability}, n=${sampleSize}] • WR=${Math.round(winRatePct)}%, Exp=${expectancyR >= 0 ? "+" : ""}${expectancyR.toFixed(2)}R • adj=${roundedDelta >= 0 ? "+" : ""}${roundedDelta.toFixed(2)} pts`
        };
    }

    private static unavailableImpact(reason: string): HistoricalEvidenceImpact {
        return {
            available: false,
            evidenceReliability: HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            scoreAdjustment: 0,
            confidenceAdjustment: 0,
            riskCautionFlag: false,
            continuationProbabilityPct: 0,
            reversalProbabilityPct: 0,
            historicalWinRatePct: 0,
            sampleSize: 0,
            explanation: reason
        };
    }
}
