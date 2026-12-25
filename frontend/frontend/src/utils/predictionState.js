export const PREDICTION_BUCKETS = [
    { value: "0-5", label: "0–5 runs" },
    { value: "6-10", label: "6–10 runs" },
    { value: "11+", label: "11+ runs" }
];

export const MAX_OVERS_PER_INNINGS = 20;

/**
 * Computes the next open (not yet started) 0-indexed over number for predictions.
 * Returns null if the match innings is already at the final over limit.
 */
export function getDefaultTargetOver(match, annotatedBalls = [], maxOvers = MAX_OVERS_PER_INNINGS) {
    if (!match) return 0;
    const currentInnings = Number(match.currentInnings) || 1;
    const legalBalls = Math.max(0, Number(match.legalBalls) || 0);
    const currentLegalOver = Math.floor(legalBalls / 6);

    const hasBallInCurrentOver = annotatedBalls.some(
        (b) => (b.innings ?? 1) === currentInnings && b.overNumber === currentLegalOver
    );

    const candidate = hasBallInCurrentOver ? currentLegalOver + 1 : currentLegalOver;
    if (candidate >= maxOvers) {
        return null;
    }
    return candidate;
}

/**
 * Determines whether a target (innings, over) is locked because it has already started or ended.
 */
export function isTargetOverLocked(match, targetInnings, targetOver, annotatedBalls = [], maxOvers = MAX_OVERS_PER_INNINGS) {
    if (!match) return true;
    const currentInnings = Number(match.currentInnings) || 1;
    const legalBalls = Math.max(0, Number(match.legalBalls) || 0);
    const wickets = Math.max(0, Number(match.wickets) || 0);

    if (targetInnings < currentInnings) return true;
    if (targetOver < 0 || targetOver >= maxOvers) return true;

    if (targetInnings === currentInnings) {
        if (wickets >= 10 || legalBalls >= maxOvers * 6) return true;
        const currentLegalOver = Math.floor(legalBalls / 6);
        if (targetOver < currentLegalOver) return true;
        return annotatedBalls.some(
            (b) => (b.innings ?? 1) === targetInnings && b.overNumber === targetOver
        );
    }

    return false;
}

export function findPredictionForOver(predictions, innings, over, currentCycle = null) {
    if (!Array.isArray(predictions)) return null;
    return (
        predictions.find((p) => {
            if (p.innings !== innings || p.over !== over) return false;
            if (currentCycle !== null && p.cycle !== undefined && p.cycle !== currentCycle) {
                return false;
            }
            return true;
        }) || null
    );
}

export function formatPredictionStatus(prediction) {
    if (!prediction || prediction.status === "PENDING") {
        return "Pending";
    }
    if (prediction.status === "VOID") {
        return "Void";
    }
    if (prediction.status === "SETTLED") {
        return "Settled";
    }
    return "Pending";
}

export function formatPredictionPoints(prediction) {
    if (!prediction || prediction.status === "PENDING") {
        return "Pending";
    }
    if (prediction.status === "VOID") {
        return "Void";
    }
    if (prediction.status !== "SETTLED") {
        return "Pending";
    }
    const pts = Number(prediction.points) || 0;
    return `+${pts} pts`;
}

export function normalizeLeaderboard(entries) {
    if (!Array.isArray(entries)) return [];
    return [...entries].sort((a, b) => {
        if ((b.totalPoints ?? 0) !== (a.totalPoints ?? 0)) {
            return (b.totalPoints ?? 0) - (a.totalPoints ?? 0);
        }
        if ((b.exactCount ?? 0) !== (a.exactCount ?? 0)) {
            return (b.exactCount ?? 0) - (a.exactCount ?? 0);
        }
        const nameA = String(a.displayName || "").toLowerCase();
        const nameB = String(b.displayName || "").toLowerCase();
        if (nameA !== nameB) return nameA.localeCompare(nameB);
        return (a.userId ?? 0) - (b.userId ?? 0);
    });
}
