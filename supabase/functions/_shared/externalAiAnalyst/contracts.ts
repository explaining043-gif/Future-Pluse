/**
 * Versioned contract for the External Google AI Studio Gemini Analyst integration layer.
 *
 * IMPORTANT:
 * This module defines the strict interface, safety envelopes, and structured schemas
 * required to host the user's original Gemini AI Analyst from their separate Google AI
 * Studio project. It does NOT fabricate or replace that project's original prompts.
 */

export const EXTERNAL_AI_BRAIN_INTEGRATION_VERSION = "ext-ai-brain-v1.0.0";

export type ExternalAiBrainImportStatus =
    | "PENDING_EXTERNAL_SOURCE_IMPORT"
    | "PARTIALLY_IMPORTED"
    | "IMPORTED_VERIFIED";

export type ExternalAiManagementAction =
    | "HOLD"
    | "PARTIAL_TAKE_PROFIT"
    | "MOVE_STOP_LOSS_TO_BREAK_EVEN"
    | "UPDATE_TRAILING_STOP"
    | "CLOSE_REMAINING_POSITION"
    | "WAIT_FOR_CONFIRMATION";

export interface ExternalAiPromptModuleSlot {
    id: string;
    label: string;
    description: string;
    imported: boolean;
    version: string | null;
    content: string | null;
}

export interface ExternalAiConfidenceThresholds {
    minConfidenceToRecommendPartialTp: number;
    minConfidenceToRecommendBreakEven: number;
    minConfidenceToRecommendTrailing: number;
    minConfidenceToRecommendFullClose: number;
}

export interface ExternalAiBrainManifest {
    integrationVersion: string;
    importStatus: ExternalAiBrainImportStatus;
    originalProjectName: string | null;
    originalProjectExportChecksum: string | null;
    importedAtIso: string | null;
    modules: ExternalAiPromptModuleSlot[];
    responseSchemaJson: Record<string, unknown> | null;
    confidenceThresholds: ExternalAiConfidenceThresholds;
    notes: string;
}

export interface ExternalPositionAnalysisInput {
    requestId: string;
    userId: string;
    exchange: "BINANCE" | "BYBIT";
    environment: "DEMO" | "TESTNET" | "LIVE";
    symbol: string;
    direction: "LONG" | "SHORT";
    entryPrice: number;
    markPrice: number;
    confirmedRemainingQty: number;
    originalAuthorizedQty: number;
    leverage: number;
    unrealizedPnlUsd: number;
    currentStopLoss: number | null;
    currentTakeProfit: number | null;
    liquidationPrice: number | null;
    marketDataTimestampMs: number;
    nowMs: number;
    mtfSummary: {
        dailyTrend: string;
        fourHourStructure: string;
        oneHourMomentum: string;
        fifteenMinuteExecution: string;
        alignment: string;
    };
    adaptiveIntelligence: {
        marketRegime: string;
        lifecycleStage: string;
        reversalState: string;
        trendStrengthScore: number;
        reversalRiskScore: number;
        atr14: number;
        atrPct: number;
        selectedStrategy: string;
    };
    elliottWaveContext: {
        primaryCount: string | null;
        alternativeCount: string | null;
        invalidationLevel: number | null;
    } | null;
    fibonacciLevels: {
        retracementSummary: string | null;
        extensionSummary: string | null;
    } | null;
    supportResistanceLevels: {
        nearestSupport: number | null;
        nearestResistance: number | null;
    } | null;
    historicalEvidence: {
        insufficientData: boolean;
        sampleSize: number;
        continuationRatePct: number | null;
        reversalRatePct: number | null;
        winRatePct: number | null;
        expectancyR: number | null;
    } | null;
    tpProgress: {
        tp1Completed: boolean;
        tp2Completed: boolean;
        tp3Completed: boolean;
        breakEvenActivated: boolean;
    };
}

export interface ExternalAiStructuredDecision {
    symbol: string;
    direction: "LONG" | "SHORT";
    action: ExternalAiManagementAction;
    confidencePct: number;
    timestampMs: number;
    modelUsed: string;
    promptVersion: string;
    supportingEvidence: string[];
    opposingEvidence: string[];
    invalidationConditions: string[];
    recommendedPartialClosePct: number | null;
    recommendedStopLossPrice: number | null;
    marketStructureSummary: string;
    elliottWaveAssessment: string;
    fibonacciAssessment: string;
    trendLifecycleAssessment: string;
    reversalProbabilityPct: number | null;
    historicalAssessment: string;
    explanation: string;
    advisoryOnly: true;
}

export interface ExternalAiPositionAnalysisResult {
    status: "COMPLETED" | "CACHE_HIT" | "PENDING_EXTERNAL_SOURCE_IMPORT" | "UNAVAILABLE" | "QUOTA_LIMITED" | "REJECTED_INVALID_OUTPUT";
    importStatus: ExternalAiBrainImportStatus;
    decision: ExternalAiStructuredDecision | null;
    errorDetail: string | null;
    promptTokens: number;
    outputTokens: number;
    modelUsed: string | null;
    evaluatedAtMs: number;
    missingModules: string[];
}

export const DEFAULT_EXTERNAL_AI_RESPONSE_SCHEMA: Record<string, unknown> = {
    type: "OBJECT",
    properties: {
        action: {
            type: "STRING",
            enum: [
                "HOLD",
                "PARTIAL_TAKE_PROFIT",
                "MOVE_STOP_LOSS_TO_BREAK_EVEN",
                "UPDATE_TRAILING_STOP",
                "CLOSE_REMAINING_POSITION",
                "WAIT_FOR_CONFIRMATION"
            ]
        },
        confidence_pct: { type: "NUMBER" },
        supporting_evidence: { type: "ARRAY", items: { type: "STRING" } },
        opposing_evidence: { type: "ARRAY", items: { type: "STRING" } },
        invalidation_conditions: { type: "ARRAY", items: { type: "STRING" } },
        recommended_partial_close_pct: { type: "NUMBER" },
        recommended_stop_loss_price: { type: "NUMBER" },
        market_structure_summary: { type: "STRING" },
        elliott_wave_assessment: { type: "STRING" },
        fibonacci_assessment: { type: "STRING" },
        trend_lifecycle_assessment: { type: "STRING" },
        reversal_probability_pct: { type: "NUMBER" },
        historical_assessment: { type: "STRING" },
        explanation: { type: "STRING" }
    },
    required: [
        "action",
        "confidence_pct",
        "supporting_evidence",
        "opposing_evidence",
        "invalidation_conditions",
        "market_structure_summary",
        "elliott_wave_assessment",
        "fibonacci_assessment",
        "trend_lifecycle_assessment",
        "historical_assessment",
        "explanation"
    ]
};
