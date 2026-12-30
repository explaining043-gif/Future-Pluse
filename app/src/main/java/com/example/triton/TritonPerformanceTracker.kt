package com.example.triton

/**
 * Pure, isolated performance tracker for TRITON ENGINE.
 * Never merges statistics with ORION or ATLAS and never seeds unverified win-rate claims.
 */
class TritonPerformanceTracker(initial: TritonPerformanceSnapshot = TritonPerformanceSnapshot()) {

    private var state: TritonPerformanceSnapshot = initial

    fun snapshot(): TritonPerformanceSnapshot = state

    fun recordGenerated(decision: TritonDecision) {
        val isConfirmed = decision.status == TritonSignalStatus.CONFIRMED
        val isRejected = decision.status == TritonSignalStatus.REJECTED_RISK_FIREWALL ||
            decision.status == TritonSignalStatus.REJECTED_DATA_INVALID ||
            decision.status == TritonSignalStatus.REJECTED_SPOT_FALLBACK

        val tfKey = decision.timeframe.code
        val exKey = decision.exchange.name
        val prevTf = state.byTimeframe[tfKey] ?: TritonBucketMetrics(tfKey)
        val prevEx = state.byExchange[exKey] ?: TritonBucketMetrics(exKey)

        val rr = decision.tradeLevels?.netRiskRewardTp1?.takeIf { it.isFinite() && it > 0.0 }
        val nextRrCount = if (isConfirmed && rr != null) state.rrSampleCount + 1 else state.rrSampleCount
        val nextAvgRr = if (isConfirmed && rr != null) {
            val prevSum = (state.avgRiskReward ?: 0.0) * state.rrSampleCount
            (prevSum + rr) / nextRrCount
        } else {
            state.avgRiskReward
        }

        state = state.copy(
            totalGenerated = state.totalGenerated + 1,
            confirmedCount = state.confirmedCount + (if (isConfirmed) 1 else 0),
            rejectedCount = state.rejectedCount + (if (isRejected) 1 else 0),
            avgRiskReward = nextAvgRr,
            rrSampleCount = nextRrCount,
            byTimeframe = state.byTimeframe + (tfKey to prevTf.copy(total = prevTf.total + 1)),
            byExchange = state.byExchange + (exKey to prevEx.copy(total = prevEx.total + 1))
        )
    }

    fun recordOutcome(
        timeframeCode: String,
        exchange: TritonExchange,
        won: Boolean,
        pnlPct: Double
    ) {
        val safePnl = if (pnlPct.isFinite()) pnlPct else 0.0
        val nextCum = state.cumulativePnlPct + safePnl
        val nextPeak = maxOf(state.peakPnlPct, nextCum)
        val nextDd = maxOf(state.maxDrawdownPct, nextPeak - nextCum)

        val prevTf = state.byTimeframe[timeframeCode] ?: TritonBucketMetrics(timeframeCode)
        val prevEx = state.byExchange[exchange.name] ?: TritonBucketMetrics(exchange.name)

        state = state.copy(
            wins = state.wins + (if (won) 1 else 0),
            losses = state.losses + (if (!won) 1 else 0),
            cumulativePnlPct = nextCum,
            peakPnlPct = nextPeak,
            maxDrawdownPct = nextDd,
            byTimeframe = state.byTimeframe + (timeframeCode to prevTf.copy(
                wins = prevTf.wins + (if (won) 1 else 0),
                losses = prevTf.losses + (if (!won) 1 else 0),
                pnlPct = prevTf.pnlPct + safePnl
            )),
            byExchange = state.byExchange + (exchange.name to prevEx.copy(
                wins = prevEx.wins + (if (won) 1 else 0),
                losses = prevEx.losses + (if (!won) 1 else 0),
                pnlPct = prevEx.pnlPct + safePnl
            ))
        )
    }

    fun reset() {
        state = TritonPerformanceSnapshot()
    }
}
