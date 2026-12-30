/**
 * PositionOrderPlanner & ExchangeOrderVerifier.
 *
 * Implements the strict pre-POST idempotency lifecycle:
 *   CLAIMED (DB row written BEFORE exchange POST)
 *     -> SUBMITTED (right before/after network dispatch)
 *     -> CONFIRMED | FAILED | UNKNOWN
 *
 * NEVER write idempotency only after exchange POST, and NEVER blindly retry
 * an UNKNOWN/SUBMITTED order without first querying exchange order status!
 */

import type { VerifiedOrderResult } from "../exchangeTypes.ts";
import type { IdempotencyLifecycleState } from "./types.ts";

export interface IdempotencyRecordView {
    idempotencyKey: string;
    status: IdempotencyLifecycleState | string;
    orderId: string | null;
    attemptCount: number;
    lastError: string | null;
}

export type PreDispatchDecision =
    | { action: "DISPATCH"; reason: string }
    | { action: "RECONCILE_FIRST"; reason: string }
    | { action: "SKIP_DUPLICATE"; reason: string };

/**
 * Determines whether an action with `idempotencyKey` may dispatch to the exchange.
 */
export function evaluatePreDispatchIdempotency(existing: IdempotencyRecordView | null): PreDispatchDecision {
    if (!existing) {
        return { action: "DISPATCH", reason: "Fresh idempotency key — ready to claim before POST." };
    }
    const st = existing.status.toUpperCase();
    if (st === "CONFIRMED" || st === "VERIFIED_FILLED" || st === "VERIFIED_PARTIAL") {
        return { action: "SKIP_DUPLICATE", reason: `Action already ${st} (orderId=${existing.orderId ?? "n/a"}).` };
    }
    if (st === "SUBMITTED" || st === "UNKNOWN" || st === "CLAIMED") {
        return { action: "RECONCILE_FIRST", reason: `Prior attempt is ${st} — must verify exchange order status before retrying.` };
    }
    if (st === "FAILED") {
        if (existing.attemptCount >= 3) {
            return { action: "SKIP_DUPLICATE", reason: `Exceeded max retries (${existing.attemptCount}).` };
        }
        return { action: "DISPATCH", reason: `Prior attempt cleanly FAILED (${existing.attemptCount}) — retry allowed.` };
    }
    return { action: "RECONCILE_FIRST", reason: `Unrecognized prior status (${st}) — reconciling defensively.` };
}

/**
 * Maps a raw exchange order result into the strict persisted idempotency lifecycle state.
 */
export function classifyOrderLifecycleState(res: VerifiedOrderResult): IdempotencyLifecycleState {
    if (res.success && (res.status === "FILLED" || res.status === "PARTIALLY_FILLED")) {
        return "CONFIRMED";
    }
    if (res.status === "REJECTED" || res.status === "CANCELLED") {
        return "FAILED";
    }
    if (res.status === "UNKNOWN" || res.status === "NEW") {
        return "UNKNOWN";
    }
    return res.success ? "CONFIRMED" : "FAILED";
}
