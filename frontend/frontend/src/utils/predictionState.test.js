import test from "node:test";
import assert from "node:assert/strict";
import {
    PREDICTION_BUCKETS,
    getDefaultTargetOver,
    isTargetOverLocked,
    findPredictionForOver,
    formatPredictionPoints,
    formatPredictionStatus,
    normalizeLeaderboard
} from "./predictionState.js";

test("PREDICTION_BUCKETS exposes exact contract buckets", () => {
    assert.deepEqual(
        PREDICTION_BUCKETS.map((b) => b.value),
        ["0-5", "6-10", "11+"]
    );
});

test("getDefaultTargetOver skips started over including wide-only start", () => {
    assert.equal(getDefaultTargetOver({ currentInnings: 1, legalBalls: 0 }, []), 0);
    assert.equal(
        getDefaultTargetOver(
            { currentInnings: 1, legalBalls: 0 },
            [{ innings: 1, overNumber: 0, legalDelivery: false }]
        ),
        1
    );
    assert.equal(
        getDefaultTargetOver(
            { currentInnings: 1, legalBalls: 6 },
            [{ innings: 1, overNumber: 0, legalDelivery: true }]
        ),
        1
    );
    assert.equal(
        getDefaultTargetOver(
            { currentInnings: 1, legalBalls: 114 },
            [{ innings: 1, overNumber: 19, legalDelivery: true }]
        ),
        null
    );
});

test("isTargetOverLocked enforces past innings, started over, and innings end", () => {
    const match = { currentInnings: 1, legalBalls: 6, wickets: 1 };
    assert.equal(isTargetOverLocked(match, 1, 0, []), true);
    assert.equal(isTargetOverLocked(match, 1, 1, []), false);
    assert.equal(isTargetOverLocked(match, 1, 1, [{ innings: 1, overNumber: 1 }]), true);
    assert.equal(isTargetOverLocked({ currentInnings: 2, legalBalls: 0, wickets: 0 }, 1, 5, []), true);
    assert.equal(isTargetOverLocked({ currentInnings: 1, legalBalls: 10, wickets: 10 }, 1, 3, []), true);
    assert.equal(isTargetOverLocked(match, 2, 0, []), false);
});

test("findPredictionForOver, formatPredictionStatus and formatPredictionPoints behave accurately", () => {
    const preds = [
        { id: 1, cycle: 1, innings: 1, over: 2, bucket: "6-10", status: "SETTLED", points: 10 },
        { id: 2, cycle: 1, innings: 1, over: 3, bucket: "0-5", status: "PENDING", points: 0 },
        { id: 3, cycle: 1, innings: 2, over: 19, bucket: "11+", status: "VOID", points: 0, actualRuns: null, actualBucket: null }
    ];
    assert.equal(findPredictionForOver(preds, 1, 2, 1)?.id, 1);
    assert.equal(findPredictionForOver(preds, 1, 2, 2), null);
    assert.equal(formatPredictionStatus(preds[0]), "Settled");
    assert.equal(formatPredictionStatus(preds[1]), "Pending");
    assert.equal(formatPredictionStatus(preds[2]), "Void");
    assert.equal(formatPredictionPoints(preds[0]), "+10 pts");
    assert.equal(formatPredictionPoints(preds[1]), "Pending");
    assert.equal(formatPredictionPoints(preds[2]), "Void");
});

test("normalizeLeaderboard ranks by points, exactCount, displayName, and userId", () => {
    const ranked = normalizeLeaderboard([
        { userId: 3, displayName: "Zoe", totalPoints: 10, exactCount: 1 },
        { userId: 2, displayName: "Asha", totalPoints: 10, exactCount: 1 },
        { userId: 1, displayName: "Maya", totalPoints: 13, exactCount: 1 },
        { userId: 4, displayName: "Dev", totalPoints: 10, exactCount: 0 }
    ]);
    assert.deepEqual(ranked.map((r) => r.userId), [1, 2, 3, 4]);
});
