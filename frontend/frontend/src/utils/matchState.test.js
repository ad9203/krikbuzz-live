import test from "node:test";
import assert from "node:assert/strict";
import {
    getTeamsForInnings,
    formatOvers,
    formatRunRate,
    getBallBadge,
    annotateBallsWithOverPositions,
    applyBallEvent,
    applyCommentaryEvent,
    MAX_PENDING_COMMENTARY,
    computeReconnectDelayMs
} from "./matchState.js";

test("getTeamsForInnings swaps batting and bowling teams in innings 2", () => {
    const match = { teamA: "India", teamB: "Australia", currentInnings: 1 };
    assert.deepEqual(getTeamsForInnings(match), { battingTeam: "India", bowlingTeam: "Australia" });
    assert.deepEqual(getTeamsForInnings({ ...match, currentInnings: 2 }), {
        battingTeam: "Australia",
        bowlingTeam: "India"
    });
});

test("formatOvers and formatRunRate handle zero and fractional overs", () => {
    assert.equal(formatOvers(0), "0.0");
    assert.equal(formatOvers(4), "0.4");
    assert.equal(formatOvers(6), "1.0");
    assert.equal(formatRunRate({ totalRuns: 0, legalBalls: 0 }), "0.00");
    assert.equal(formatRunRate({ totalRuns: 7, legalBalls: 4, runRate: 10.5 }), "10.50");
});

test("getBallBadge maps normal, boundary, wicket, and extra deliveries", () => {
    assert.equal(getBallBadge({ totalRuns: 0, batterRuns: 0 }).text, "0");
    assert.equal(getBallBadge({ totalRuns: 4, batterRuns: 4 }).variant, "four");
    assert.equal(getBallBadge({ totalRuns: 6, batterRuns: 6 }).variant, "six");
    assert.equal(getBallBadge({ totalRuns: 0, wicket: true }).text, "W");
    assert.equal(getBallBadge({ totalRuns: 1, extraRuns: 1, extraType: "WIDE" }).text, "Wd");
    assert.equal(getBallBadge({ totalRuns: 5, batterRuns: 4, extraRuns: 1, extraType: "NO_BALL" }).text, "Nb+4");
    assert.equal(getBallBadge({ totalRuns: 2, extraRuns: 2, extraType: "BYE" }).text, "2B");
    assert.equal(getBallBadge({ totalRuns: 1, extraRuns: 1, extraType: "LEG_BYE" }).text, "1Lb");
});

test("annotateBallsWithOverPositions deduplicates, sorts, and skips illegal deliveries in ball count", () => {
    const annotated = annotateBallsWithOverPositions([
        { seq: 3, cycle: 1, innings: 1, overNumber: 0, batterRuns: 4, extraRuns: 0, totalRuns: 4, legalDelivery: true, wicket: false },
        { seq: 2, cycle: 1, innings: 1, overNumber: 0, batterRuns: 0, extraRuns: 1, totalRuns: 1, legalDelivery: false, extraType: "WIDE", wicket: false },
        { seq: 1, cycle: 1, innings: 1, overNumber: 0, batterRuns: 1, extraRuns: 0, totalRuns: 1, legalDelivery: true, wicket: false },
        { seq: 2, cycle: 1, innings: 1, overNumber: 0, batterRuns: 0, extraRuns: 1, totalRuns: 1, legalDelivery: false, extraType: "WIDE", wicket: false }
    ]);

    assert.deepEqual(annotated.map((b) => b.seq), [1, 2, 3]);
    assert.deepEqual(annotated.map((b) => b.displayOverBall), ["0.1", "0.1", "0.2"]);
});

test("applyBallEvent accepts only seq > lastProcessedSeq and never applies stale scoreboard", () => {
    const initial = {
        match: { id: "demo", teamA: "India", teamB: "Australia", currentInnings: 1, totalRuns: 7, wickets: 0, legalBalls: 4, overs: "0.4", runRate: 10.5 },
        balls: [{ seq: 4, innings: 1, overNumber: 0, totalRuns: 2, legalDelivery: true }],
        lastProcessedSeq: 4,
        lastScoreboardSeq: 4
    };

    // Duplicate seq 4 ignored
    assert.equal(applyBallEvent(initial, { type: "ball", matchId: "demo", seq: 4 }, "demo").accepted, false);
    // Stale seq 3 ignored
    assert.equal(applyBallEvent(initial, { type: "ball", matchId: "demo", seq: 3 }, "demo").accepted, false);
    // Wrong match ignored
    assert.equal(applyBallEvent(initial, { type: "ball", matchId: "other", seq: 5 }, "demo").accepted, false);
    // Non-ball event ignored
    assert.equal(applyBallEvent(initial, { type: "chat", matchId: "demo", seq: 5 }, "demo").accepted, false);

    // Valid live event seq 5 updates feed and scoreboard
    const liveResult = applyBallEvent(
        initial,
        {
            type: "ball",
            matchId: "demo",
            seq: 5,
            innings: 1,
            overNumber: 0,
            totalRuns: 4,
            legalDelivery: true,
            scoreboard: { currentInnings: 1, totalRuns: 11, wickets: 0, legalBalls: 5, overs: "0.5", runRate: 13.2 }
        },
        "demo"
    );
    assert.equal(liveResult.accepted, true);
    assert.equal(liveResult.needsScoreRefresh, false);
    assert.equal(liveResult.state.lastProcessedSeq, 5);
    assert.equal(liveResult.state.match.totalRuns, 11);
    assert.equal(liveResult.state.match.overs, "0.5");

    // Replay event without scoreboard sets needsScoreRefresh=true
    const replayResult = applyBallEvent(
        liveResult.state,
        { type: "ball", matchId: "demo", seq: 6, innings: 1, overNumber: 0, totalRuns: 1, legalDelivery: true, scoreboard: null },
        "demo"
    );
    assert.equal(replayResult.accepted, true);
    assert.equal(replayResult.needsScoreRefresh, true);
    assert.equal(replayResult.state.match.totalRuns, 11);
    assert.equal(replayResult.state.lastScoreboardSeq, 5);
});

test("computeReconnectDelayMs uses capped exponential backoff", () => {
    assert.equal(computeReconnectDelayMs(0), 1000);
    assert.equal(computeReconnectDelayMs(1), 2000);
    assert.equal(computeReconnectDelayMs(2), 4000);
    assert.equal(computeReconnectDelayMs(3), 8000);
    assert.equal(computeReconnectDelayMs(4), 15000);
    assert.equal(computeReconnectDelayMs(10), 15000);
});

test("applyCommentaryEvent updates existing ball without altering scoreboard or seq", () => {
    const initial = {
        match: { id: "demo", totalRuns: 11, wickets: 1, legalBalls: 5, overs: "0.5", runRate: 13.2 },
        balls: [
            { seq: 4, commentary: "Static 4." },
            { seq: 5, commentary: "Static 5." }
        ],
        lastProcessedSeq: 5,
        lastScoreboardSeq: 5,
        pendingCommentaryBySeq: {}
    };

    const res = applyCommentaryEvent(
        initial,
        { type: "commentary", matchId: "demo", seq: 5, commentary: "Four runs! India move to 11/1." },
        "demo"
    );
    assert.equal(res.applied, true);
    assert.equal(res.buffered, false);
    assert.equal(res.state.balls[1].commentary, "Four runs! India move to 11/1.");
    assert.equal(res.state.balls[1].commentarySource, "ai");
    assert.deepEqual(res.state.balls.map((b) => b.seq), [4, 5]);
    assert.equal(res.state.lastProcessedSeq, 5);
    assert.equal(res.state.lastScoreboardSeq, 5);
    assert.equal(res.state.match.totalRuns, 11);

    // Duplicate commentary ignored
    const dup = applyCommentaryEvent(
        res.state,
        { type: "commentary", matchId: "demo", seq: 5, commentary: "Four runs! India move to 11/1." },
        "demo"
    );
    assert.equal(dup.applied, false);
});

test("applyCommentaryEvent buffers commentary arriving before ball and attaches it on ball arrival", () => {
    const initial = {
        match: { id: "demo", totalRuns: 0, wickets: 0, legalBalls: 0, overs: "0.0", runRate: 0 },
        balls: [],
        lastProcessedSeq: 0,
        lastScoreboardSeq: 0,
        pendingCommentaryBySeq: {}
    };

    const buffered = applyCommentaryEvent(
        initial,
        { type: "commentary", matchId: "demo", seq: 1, commentary: "Six! India open with 6/0." },
        "demo"
    );
    assert.equal(buffered.applied, true);
    assert.equal(buffered.buffered, true);
    assert.equal(buffered.state.pendingCommentaryBySeq[1], "Six! India open with 6/0.");

    const ballRes = applyBallEvent(
        buffered.state,
        {
            type: "ball",
            matchId: "demo",
            seq: 1,
            innings: 1,
            overNumber: 0,
            totalRuns: 6,
            legalDelivery: true,
            commentary: "Static six.",
            scoreboard: { currentInnings: 1, totalRuns: 6, wickets: 0, legalBalls: 1, overs: "0.1", runRate: 36.0 }
        },
        "demo"
    );
    assert.equal(ballRes.accepted, true);
    assert.equal(ballRes.state.balls[0].commentary, "Six! India open with 6/0.");
    assert.equal(ballRes.state.balls[0].commentarySource, "ai");
    assert.equal(ballRes.state.pendingCommentaryBySeq[1], undefined);
});

test("applyCommentaryEvent ignores wrong match, invalid seq, blank text, and bounds buffer", () => {
    let state = {
        match: null,
        balls: [],
        lastProcessedSeq: 0,
        lastScoreboardSeq: 0,
        pendingCommentaryBySeq: {}
    };

    assert.equal(applyCommentaryEvent(state, { type: "commentary", matchId: "other", seq: 1, commentary: "Hi" }, "demo").applied, false);
    assert.equal(applyCommentaryEvent(state, { type: "commentary", matchId: "demo", seq: 0, commentary: "Hi" }, "demo").applied, false);
    assert.equal(applyCommentaryEvent(state, { type: "commentary", matchId: "demo", seq: -2, commentary: "Hi" }, "demo").applied, false);
    assert.equal(applyCommentaryEvent(state, { type: "commentary", matchId: "demo", seq: 1, commentary: "   " }, "demo").applied, false);

    for (let i = 1; i <= MAX_PENDING_COMMENTARY + 5; i++) {
        state = applyCommentaryEvent(
            state,
            { type: "commentary", matchId: "demo", seq: i, commentary: `Line ${i}` },
            "demo"
        ).state;
    }
    assert.equal(Object.keys(state.pendingCommentaryBySeq).length, MAX_PENDING_COMMENTARY);
    assert.equal(state.pendingCommentaryBySeq[1], undefined);
    assert.equal(state.pendingCommentaryBySeq[MAX_PENDING_COMMENTARY + 5], `Line ${MAX_PENDING_COMMENTARY + 5}`);
});
