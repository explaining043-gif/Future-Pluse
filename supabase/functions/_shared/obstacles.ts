import type { PriceActionSetup, StructuralLevel } from "./priceAction.ts";
import type { NetTradePlan } from "./risk.ts";

export const ObstacleCategory = {
    STRONG_OBSTACLE: "STRONG_OBSTACLE",
    MODERATE_OBSTACLE: "MODERATE_OBSTACLE",
    WEAK_OBSTACLE: "WEAK_OBSTACLE",
    NO_SIGNIFICANT_OBSTACLE: "NO_SIGNIFICANT_OBSTACLE"
} as const;
export type ObstacleCategory = (typeof ObstacleCategory)[keyof typeof ObstacleCategory];

export interface StructuralObstacleAssessment {
    category: ObstacleCategory;
    obstaclePrice: number | null;
    distanceAtr: number | null;
    distancePct: number | null;
    wallStrengthScore: number;
    threatIndex: number;
    tp1SpacePct: number | null;
    obstacleNetRr: number | null;
    passed: boolean;
    reason: string;
}

interface CandidateEvaluation {
    level: StructuralLevel;
    htfConfluence: string[];
    gap: number;
    distanceAtr: number;
    distancePct: number;
    tp1SpaceRatio: number;
    obstacleNetRr: number;
    wallStrengthScore: number;
    threatIndex: number;
    category: ObstacleCategory;
}

function severityRank(cat: ObstacleCategory): number {
    switch (cat) {
        case ObstacleCategory.STRONG_OBSTACLE: return 3;
        case ObstacleCategory.MODERATE_OBSTACLE: return 2;
        case ObstacleCategory.WEAK_OBSTACLE: return 1;
        case ObstacleCategory.NO_SIGNIFICANT_OBSTACLE: return 0;
    }
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function scoreCandidate(
    lvl: StructuralLevel,
    htf: string[],
    isShort: boolean,
    entryPrice: number,
    safeAtr: number,
    tp1Dist: number,
    frictionPerUnit: number,
    netRiskPerUnit: number,
    minNetRr: number
): CandidateEvaluation {
    const gap = !isShort ? lvl.price - entryPrice : entryPrice - lvl.price;
    const dAtr = Math.max(0, gap / safeAtr);
    const distPct = (gap / Math.max(1e-9, entryPrice)) * 100.0;
    const tp1Space = Math.max(0, gap / tp1Dist);
    const obsNetRr = Math.max(0, gap - frictionPerUnit) / Math.max(1e-9, netRiskPerUnit);

    const htfSum =
        (htf.includes("1h") ? 0.24 : 0.0) +
        (htf.includes("4h") ? 0.40 : 0.0) +
        (htf.includes("1d") ? 0.52 : 0.0);
    const hHtf = Math.min(1.0, htfSum);

    const sReact = Math.min(35.0, 11.0 * lvl.weightedReactions);
    const sRej = 20.0 * clamp(lvl.rejectionStrength / 0.55, 0.0, 1.0);
    const sVol = 20.0 * clamp((lvl.volumeRatioAtLevel - 0.70) / 1.00, 0.0, 1.0);
    const sHtf = 25.0 * hHtf;
    const pBreak = (lvl.invalidationCount === 1 || lvl.lastReactionAgeBars > 75) ? 12.0 : 0.0;

    const sWall = clamp(sReact + sRej + sVol + sHtf - pBreak, 0.0, 100.0);
    const phi = clamp((1.50 - dAtr) / 1.25, 0.0, 1.0);
    const theta = sWall * (0.55 + 0.45 * phi);

    const sWallInt = clamp(Math.round(sWall), 0, 100);
    const thetaInt = clamp(Math.round(theta), 0, 100);

    const hasMajorHtfConfluence = (htf.includes("4h") || htf.includes("1d")) &&
        lvl.reactionCount >= 2 && lvl.lastReactionAgeBars <= 60;

    let category: ObstacleCategory;
    if (dAtr >= 1.50 && tp1Space >= 1.05 && obsNetRr >= minNetRr) {
        category = ObstacleCategory.NO_SIGNIFICANT_OBSTACLE;
    } else if (sWall >= 70.0 || theta >= 68.0 || hasMajorHtfConfluence) {
        category = ObstacleCategory.STRONG_OBSTACLE;
    } else if (sWall >= 40.0 || theta >= 38.0) {
        category = ObstacleCategory.MODERATE_OBSTACLE;
    } else {
        category = ObstacleCategory.WEAK_OBSTACLE;
    }

    return {
        level: lvl,
        htfConfluence: htf,
        gap,
        distanceAtr: dAtr,
        distancePct: distPct,
        tp1SpaceRatio: tp1Space,
        obstacleNetRr: obsNetRr,
        wallStrengthScore: sWallInt,
        threatIndex: thetaInt,
        category
    };
}

export function assessStructuralObstacles(
    isShort: boolean,
    entryTimeframe: string,
    entryClosePrice: number,
    atr14: number,
    entryVolumeRatio: number,
    candidatePlan: NetTradePlan | null,
    entryPa: PriceActionSetup,
    tfPriceActionMap: Record<string, PriceActionSetup>,
    minNetRiskRewardRatio = 1.5,
    atrSlMultiplier = 1.5,
    takerFeeRatePct = 0.05,
    slippagePct = 0.03,
    estimatedFundingCostPct = 0.01
): StructuralObstacleAssessment {
    const entryPrice = candidatePlan?.entryPrice ?? entryClosePrice;
    const safeAtr = Math.max(atr14, entryPrice * 0.001);
    const tp1 = candidatePlan?.takeProfit1 ?? (!isShort ? entryPrice + safeAtr * 2.25 : Math.max(entryPrice * 0.1, entryPrice - safeAtr * 2.25));
    const tp2 = candidatePlan?.takeProfit2 ?? (!isShort ? entryPrice + safeAtr * 3.75 : Math.max(entryPrice * 0.05, entryPrice - safeAtr * 3.75));

    const tp1Dist = Math.max(safeAtr * 0.5, Math.abs(tp1 - entryPrice));
    const tp2Dist = Math.max(safeAtr * 1.0, Math.abs(tp2 - entryPrice));
    const corridorMaxGap = Math.max(safeAtr * 1.50, tp2Dist * 1.15);

    const frictionPct = candidatePlan
        ? (candidatePlan.roundTripFeeAndSlippagePct + candidatePlan.estimatedFundingCostPct)
        : (2.0 * takerFeeRatePct + 2.0 * slippagePct + estimatedFundingCostPct);
    const frictionPerUnit = entryPrice * (frictionPct / 100.0);
    const netRiskPerUnit = candidatePlan
        ? (Math.abs(candidatePlan.entryPrice - candidatePlan.stopLoss) + frictionPerUnit)
        : (safeAtr * atrSlMultiplier + frictionPerUnit);
    const minNetRr = Math.max(1.0, minNetRiskRewardRatio);

    const entryCandidates = (!isShort ? entryPa.resistanceLevels : entryPa.supportLevels)
        .filter((lvl) => !lvl.isInvalidated)
        .filter((lvl) => {
            const gap = !isShort ? lvl.price - entryPrice : entryPrice - lvl.price;
            return gap > 0.0 && gap <= corridorMaxGap;
        });

    const htfTfs = ["1h", "4h", "1d"].filter((tf) => tf !== entryTimeframe);
    const htfCandidates: StructuralLevel[] = [];
    for (const tf of htfTfs) {
        const pa = tfPriceActionMap[tf];
        if (!pa) continue;
        const lvls = !isShort ? pa.resistanceLevels : pa.supportLevels;
        for (const lvl of lvls) {
            if (lvl.isInvalidated) continue;
            const gap = !isShort ? lvl.price - entryPrice : entryPrice - lvl.price;
            if (gap > 0.0 && gap <= corridorMaxGap) {
                htfCandidates.push(lvl);
            }
        }
    }

    const matchTol = Math.max(entryPrice * 0.005, safeAtr * 0.65);
    const mergedPairs: Array<[StructuralLevel, string[]]> = [];
    const matchedHtfIds = new Set<number>();

    for (const lvl of entryCandidates) {
        const matchedTfs: string[] = [];
        htfCandidates.forEach((htfLvl, idx) => {
            if (Math.abs(htfLvl.price - lvl.price) <= matchTol) {
                matchedTfs.push(htfLvl.sourceTimeframe);
                matchedHtfIds.add(idx);
            }
        });
        mergedPairs.push([lvl, Array.from(new Set(matchedTfs))]);
    }

    htfCandidates.forEach((htfLvl, idx) => {
        if (!matchedHtfIds.has(idx)) {
            mergedPairs.push([htfLvl, [htfLvl.sourceTimeframe]]);
        }
    });

    if (mergedPairs.length === 0) {
        return {
            category: ObstacleCategory.NO_SIGNIFICANT_OBSTACLE,
            obstaclePrice: null,
            distanceAtr: null,
            distancePct: null,
            wallStrengthScore: 0,
            threatIndex: 0,
            tp1SpacePct: null,
            obstacleNetRr: null,
            passed: true,
            reason: `No active opposing S&R obstacle within ${(corridorMaxGap / safeAtr).toFixed(2)}x ATR corridor`
        };
    }

    const evaluated = mergedPairs.map(([lvl, htf]) =>
        scoreCandidate(lvl, htf, isShort, entryPrice, safeAtr, tp1Dist, frictionPerUnit, netRiskPerUnit, minNetRr)
    );

    const activeThreats = evaluated.filter((e) => e.category !== ObstacleCategory.NO_SIGNIFICANT_OBSTACLE);
    if (activeThreats.length === 0) {
        const farthest = evaluated.reduce((min, e) => (e.tp1SpaceRatio < min.tp1SpaceRatio ? e : min), evaluated[0]);
        return {
            category: ObstacleCategory.NO_SIGNIFICANT_OBSTACLE,
            obstaclePrice: farthest.level.price,
            distanceAtr: farthest.distanceAtr,
            distancePct: farthest.distancePct,
            wallStrengthScore: 0,
            threatIndex: 0,
            tp1SpacePct: farthest.tp1SpaceRatio * 100.0,
            obstacleNetRr: farthest.obstacleNetRr,
            passed: true,
            reason: `Nearest opposing level @ ${farthest.level.price.toFixed(4)} sits ${farthest.distanceAtr.toFixed(2)}x ATR (${(farthest.tp1SpaceRatio * 100).toFixed(0)}% TP1, ${farthest.obstacleNetRr.toFixed(2)}R net)`
        };
    }

    activeThreats.sort((a, b) => {
        const rankDiff = severityRank(b.category) - severityRank(a.category);
        if (rankDiff !== 0) return rankDiff;
        const threatDiff = b.threatIndex - a.threatIndex;
        if (threatDiff !== 0) return threatDiff;
        return a.tp1SpaceRatio - b.tp1SpaceRatio;
    });
    const primary = activeThreats[0];

    let passed = true;
    let reason = "";
    const tp1Pct = primary.tp1SpaceRatio * 100.0;
    const htfTag = primary.htfConfluence.length === 0 ? "Entry TF" : primary.htfConfluence.join("/");

    if (primary.category === ObstacleCategory.STRONG_OBSTACLE) {
        const requiredNetRr = Math.max(1.15, 0.85 * minNetRr);
        passed = primary.distanceAtr >= 1.15 && primary.tp1SpaceRatio >= 0.95 && primary.obstacleNetRr >= requiredNetRr;
        reason = passed
            ? `STRONG OBSTACLE @ ${primary.level.price.toFixed(4)} cleared (${primary.distanceAtr.toFixed(2)}x ATR)`
            : `STRONG OBSTACLE @ ${primary.level.price.toFixed(4)} (S=${primary.wallStrengthScore}/100, ${htfTag}): ${primary.distanceAtr.toFixed(2)}x ATR, ${tp1Pct.toFixed(0)}% TP1 space, ${primary.obstacleNetRr.toFixed(2)}R net`;
    } else if (primary.category === ObstacleCategory.MODERATE_OBSTACLE) {
        passed = (primary.tp1SpaceRatio >= 0.80 || primary.distanceAtr >= 0.65) && primary.obstacleNetRr >= 1.05;
        reason = passed
            ? `MODERATE OBSTACLE @ ${primary.level.price.toFixed(4)} passed clearance (${primary.obstacleNetRr.toFixed(2)}R net)`
            : `MODERATE OBSTACLE @ ${primary.level.price.toFixed(4)} (S=${primary.wallStrengthScore}/100): ${tp1Pct.toFixed(0)}% TP1 space, ${primary.obstacleNetRr.toFixed(2)}R net (< 1.05R min)`;
    } else if (primary.category === ObstacleCategory.WEAK_OBSTACLE) {
        const microChoke = primary.distanceAtr < 0.25 &&
            primary.tp1SpaceRatio < 0.50 &&
            primary.obstacleNetRr < 0.80 &&
            entryVolumeRatio < 1.15;
        passed = !microChoke;
        reason = passed
            ? `WEAK OBSTACLE @ ${primary.level.price.toFixed(4)} cleared (${primary.distanceAtr.toFixed(2)}x ATR)`
            : `Immediate WEAK OBSTACLE cap @ ${primary.level.price.toFixed(4)} (<0.25x ATR & <0.80R net)`;
    }

    return {
        category: primary.category,
        obstaclePrice: primary.level.price,
        distanceAtr: primary.distanceAtr,
        distancePct: primary.distancePct,
        wallStrengthScore: primary.wallStrengthScore,
        threatIndex: primary.threatIndex,
        tp1SpacePct: tp1Pct,
        obstacleNetRr: primary.obstacleNetRr,
        passed,
        reason
    };
}
