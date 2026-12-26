/**
 * Explicit registry for importing the original Gemini AI Analyst artifacts from the user's
 * separate Google AI Studio project.
 *
 * ZERO FABRICATION POLICY:
 * Every slot starts as `imported: false, content: null`. The integration layer will report
 * `PENDING_EXTERNAL_SOURCE_IMPORT` until the authentic source files/instructions are
 * supplied by the user and verified.
 */

import {
    EXTERNAL_AI_BRAIN_INTEGRATION_VERSION,
    type ExternalAiBrainImportStatus,
    type ExternalAiBrainManifest,
    type ExternalAiPromptModuleSlot
} from "./contracts.ts";

export const REQUIRED_EXTERNAL_AI_MODULE_IDS = [
    "system_instructions",
    "master_prompt",
    "market_analysis_prompt",
    "chart_interpretation_prompt",
    "position_management_prompt",
    "elliott_wave_instructions",
    "fibonacci_instructions",
    "support_resistance_logic",
    "market_structure_rules",
    "trend_lifecycle_rules",
    "reversal_detection_rules",
    "historical_intelligence_instructions"
] as const;

export type ExternalAiModuleId = (typeof REQUIRED_EXTERNAL_AI_MODULE_IDS)[number];

const DEFAULT_PENDING_MODULES: ExternalAiPromptModuleSlot[] = [
    {
        id: "system_instructions",
        label: "Original System Instructions",
        description: "Core persona, mandate, and constraints from the external AI Studio project.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "master_prompt",
        label: "Original Master Prompt",
        description: "Primary orchestration prompt template governing full trade/market reasoning.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "market_analysis_prompt",
        label: "Market Analysis Prompt",
        description: "Multi-timeframe market context synthesis rules.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "chart_interpretation_prompt",
        label: "Chart Interpretation Prompt",
        description: "Price action, candle structure, and visual/numeric chart interpretation logic.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "position_management_prompt",
        label: "Position Management Prompt",
        description: "Open-position evaluation rules (HOLD, TP, BE, trailing, close, wait).",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "elliott_wave_instructions",
        label: "Elliott Wave Analysis Instructions",
        description: "Wave counting, impulse/corrective, and invalidation rules.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "fibonacci_instructions",
        label: "Fibonacci Analysis Instructions",
        description: "Retracement, extension, and confluence zone rules.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "support_resistance_logic",
        label: "Support & Resistance Logic",
        description: "Key structural level scoring and reaction rules.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "market_structure_rules",
        label: "Market Structure Rules",
        description: "BOS, CHoCH, liquidity sweeps, and structural shift rules.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "trend_lifecycle_rules",
        label: "Trend Lifecycle Rules",
        description: "Early/developing/mature/exhausted trend classification logic.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "reversal_detection_rules",
        label: "Reversal Detection Rules",
        description: "Multi-factor confirmation requirements for reversal alerts and exits.",
        imported: false,
        version: null,
        content: null
    },
    {
        id: "historical_intelligence_instructions",
        label: "Historical Intelligence Instructions",
        description: "Rules for weighting historical evidence against live price action.",
        imported: false,
        version: null,
        content: null
    }
];

export function computeImportStatus(modules: ExternalAiPromptModuleSlot[]): ExternalAiBrainImportStatus {
    const importedCount = modules.filter((m) => m.imported && typeof m.content === "string" && m.content.trim().length > 0).length;
    if (importedCount === 0) return "PENDING_EXTERNAL_SOURCE_IMPORT";
    if (importedCount < modules.length) return "PARTIALLY_IMPORTED";
    return "IMPORTED_VERIFIED";
}

export function getMissingModuleIds(manifest: ExternalAiBrainManifest): string[] {
    return manifest.modules
        .filter((m) => !m.imported || !m.content || m.content.trim().length === 0)
        .map((m) => m.id);
}

/**
 * Default manifest strictly representing the honest pre-import state.
 */
export function getDefaultExternalAiBrainManifest(): ExternalAiBrainManifest {
    const modules = DEFAULT_PENDING_MODULES.map((m) => ({ ...m }));
    return {
        integrationVersion: EXTERNAL_AI_BRAIN_INTEGRATION_VERSION,
        importStatus: computeImportStatus(modules),
        originalProjectName: null,
        originalProjectExportChecksum: null,
        importedAtIso: null,
        modules,
        responseSchemaJson: null,
        confidenceThresholds: {
            minConfidenceToRecommendPartialTp: 65,
            minConfidenceToRecommendBreakEven: 60,
            minConfidenceToRecommendTrailing: 62,
            minConfidenceToRecommendFullClose: 75
        },
        notes: "Pending authentic export from the user's separate Google AI Studio project. No replacement instructions have been fabricated."
    };
}

export function createManifestWithImportedModules(params: {
    originalProjectName: string;
    exportChecksum?: string | null;
    importedAtIso?: string;
    contentsByModuleId: Partial<Record<ExternalAiModuleId, { content: string; version?: string }>>;
    responseSchemaJson?: Record<string, unknown> | null;
    confidenceThresholds?: Partial<ExternalAiBrainManifest["confidenceThresholds"]>;
}): ExternalAiBrainManifest {
    const base = getDefaultExternalAiBrainManifest();
    const modules = base.modules.map((slot) => {
        const supplied = params.contentsByModuleId[slot.id as ExternalAiModuleId];
        if (supplied && typeof supplied.content === "string" && supplied.content.trim().length > 0) {
            return {
                ...slot,
                imported: true,
                version: supplied.version ?? "1.0.0",
                content: supplied.content.trim()
            };
        }
        return slot;
    });
    const status = computeImportStatus(modules);
    return {
        ...base,
        importStatus: status,
        originalProjectName: params.originalProjectName.trim() || null,
        originalProjectExportChecksum: params.exportChecksum ?? null,
        importedAtIso: params.importedAtIso ?? new Date().toISOString(),
        modules,
        responseSchemaJson: params.responseSchemaJson ?? null,
        confidenceThresholds: {
            ...base.confidenceThresholds,
            ...(params.confidenceThresholds ?? {})
        },
        notes: status === "IMPORTED_VERIFIED"
            ? `Imported all ${modules.length} modules from ${params.originalProjectName}.`
            : `Partially imported ${modules.filter((m) => m.imported).length}/${modules.length} modules from ${params.originalProjectName}.`
    };
}
