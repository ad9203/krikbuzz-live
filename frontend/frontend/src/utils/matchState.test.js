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
    applyCycleStartedEvent,
    computeChaseState,
    computeCountdownSeconds,
    filterBallsByCycle,
    mergeMatchResults,
    parsePersistedIstTimestampMs,
    parseUtcTimestampMs,
    resolveInitialResults,
    MAX_PENDING_COMMENTARY,
    computeReconnectDelayMs,
    MATCH_LOAD_ERROR_MESSAGE,
    buildInitialLoadKey,
    pickDefaultMatchId,
    resolveInitialLoadTargetId,
    shouldApplyLoadResult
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

test("filterBallsByCycle isolates recent balls without altering global seq", () => {
    const allBalls = [
        { seq: 10, cycle: 1, innings: 2, totalRuns: 4 },
        { seq: 11, cycle: 1, innings: 2, totalRuns: 6 },
        { seq: 12, cycle: 2, innings: 1, totalRuns: 1 }
    ];
    assert.deepEqual(filterBallsByCycle(allBalls, 1).map((b) => b.seq), [10, 11]);
    assert.deepEqual(filterBallsByCycle(allBalls, 2).map((b) => b.seq), [12]);
    assert.deepEqual(filterBallsByCycle(allBalls, 3), []);
    // Legacy ball objects without cycle default to cycle 1
    assert.deepEqual(filterBallsByCycle([{ seq: 1, totalRuns: 1 }], 1).map((b) => b.seq), [1]);
});

test("applyCycleStartedEvent resets scoreboard and recent cycle while preserving global lastProcessedSeq", () => {
    const state = {
        match: {
            id: "demo",
            teamA: "India",
            teamB: "Australia",
            currentCycle: 1,
            currentInnings: 2,
            totalRuns: 166,
            wickets: 4,
            legalBalls: 110,
            overs: "18.2",
            runRate: 9.05
        },
        balls: [{ seq: 120, cycle: 1, innings: 2, totalRuns: 4 }],
        activeCycle: 1,
        lastProcessedSeq: 120,
        lastScoreboardSeq: 120,
        pendingCommentaryBySeq: {}
    };

    const res = applyCycleStartedEvent(
        state,
        { type: "cycle_started", matchId: "demo", cycle: 2, previousCycle: 1 },
        "demo"
    );
    assert.equal(res.accepted, true);
    assert.equal(res.state.activeCycle, 2);
    assert.equal(res.state.lastProcessedSeq, 120);
    assert.equal(res.state.lastScoreboardSeq, 120);
    assert.equal(res.state.match.currentCycle, 2);
    assert.equal(res.state.match.currentInnings, 1);
    assert.equal(res.state.match.totalRuns, 0);
    assert.equal(res.state.match.wickets, 0);
    assert.equal(res.state.match.legalBalls, 0);
    assert.equal(res.state.match.overs, "0.0");
    assert.equal(res.state.match.runRate, 0);
    assert.deepEqual(filterBallsByCycle(res.state.balls, res.state.activeCycle), []);

    // Duplicate or stale cycle_started is ignored
    assert.equal(
        applyCycleStartedEvent(res.state, { type: "cycle_started", matchId: "demo", cycle: 2, previousCycle: 1 }, "demo").accepted,
        false
    );
    // Next cycle-2 ball advances global seq monotonically
    const ballRes = applyBallEvent(
        res.state,
        {
            type: "ball",
            matchId: "demo",
            seq: 121,
            cycle: 2,
            innings: 1,
            overNumber: 0,
            totalRuns: 6,
            legalDelivery: true,
            scoreboard: { currentCycle: 2, currentInnings: 1, totalRuns: 6, wickets: 0, legalBalls: 1, overs: "0.1", runRate: 36.0 }
        },
        "demo"
    );
    assert.equal(ballRes.accepted, true);
    assert.equal(ballRes.state.lastProcessedSeq, 121);
    assert.deepEqual(filterBallsByCycle(ballRes.state.balls, ballRes.state.activeCycle).map((b) => b.seq), [121]);
});

test("resolveInitialResults and mergeMatchResults recover results safely without fabrication", () => {
    // Empty API response produces NO fabricated banner or history
    assert.deepEqual(resolveInitialResults([], 1, 10000), {
        activeResult: null,
        countdownDeadlineMs: 0,
        recentResults: []
    });

    const c1 = { cycle: 1, resultSummary: "Australia won by 6 wickets", completedAt: "2026-12-25T10:00:00Z" };
    const c2 = { cycle: 2, resultSummary: "India won by 10 runs", completedAt: "2026-12-25T10:05:00Z" };
    const nowDuringDelay = Date.parse("2026-12-25T10:05:02Z");

    // Current cycle matches latest persisted result -> active banner with 3s countdown left
    const active = resolveInitialResults([c1, c2], 2, nowDuringDelay, 5000);
    assert.equal(active.activeResult.cycle, 2);
    assert.equal(computeCountdownSeconds(active.countdownDeadlineMs, nowDuringDelay), 3);
    assert.deepEqual(active.recentResults.map((r) => r.cycle), [1]);

    // Match already in cycle 3 -> both results appear in recent history, no active banner
    const afterRollover = resolveInitialResults([c1, c2], 3, nowDuringDelay, 5000);
    assert.equal(afterRollover.activeResult, null);
    assert.equal(afterRollover.countdownDeadlineMs, 0);
    assert.deepEqual(afterRollover.recentResults.map((r) => r.cycle), [2, 1]);

    // mergeMatchResults deduplicates and orders DESC
    assert.deepEqual(mergeMatchResults([c1], [c2, c1]).map((r) => r.cycle), [2, 1]);
});

test("parseUtcTimestampMs interprets offset-less backend timestamps consistently as UTC", () => {
    const withZ = parseUtcTimestampMs("2026-12-25T10:05:00Z");
    const offsetLess = parseUtcTimestampMs("2026-12-25T10:05:00");
    const withOffset = parseUtcTimestampMs("2026-12-25T15:35:00+05:30");

    assert.equal(offsetLess, withZ);
    assert.equal(withOffset, withZ);
    assert.ok(Number.isNaN(parseUtcTimestampMs("")));
    assert.ok(Number.isNaN(parseUtcTimestampMs(null)));

    // Refresh countdown on offset-less IST timestamp uses exact IST -> UTC delta regardless of browser TZ
    const nowUtc = Date.parse("2026-12-25T14:30:02Z");
    const recoveredIst = resolveInitialResults(
        [{ cycle: 4, resultSummary: "India won by 2 runs", completedAt: "2026-12-25T20:00:00" }],
        4,
        nowUtc,
        5000
    );
    assert.equal(computeCountdownSeconds(recoveredIst.countdownDeadlineMs, nowUtc), 3);

    // Explicit Z and numeric offsets are preserved exactly
    assert.equal(parsePersistedIstTimestampMs("2026-12-25T14:30:00Z"), Date.parse("2026-12-25T14:30:00Z"));
    assert.equal(parsePersistedIstTimestampMs("2026-12-25T14:30:00+00:00"), Date.parse("2026-12-25T14:30:00Z"));
    assert.equal(parsePersistedIstTimestampMs("2026-12-25T20:00:00+05:30"), Date.parse("2026-12-25T14:30:00Z"));
    assert.equal(parsePersistedIstTimestampMs("2026-12-25T20:00:00"), Date.parse("2026-12-25T14:30:00Z"));
    assert.ok(Number.isNaN(parsePersistedIstTimestampMs("")));
    assert.ok(Number.isNaN(parsePersistedIstTimestampMs(null)));

    // Refresh countdown on explicit Z timestamp remains exact (3s)
    const recoveredUtc = resolveInitialResults(
        [{ cycle: 5, resultSummary: "Australia won by 4 wickets", completedAt: "2026-12-25T14:30:00Z" }],
        5,
        nowUtc,
        5000
    );
    assert.equal(computeCountdownSeconds(recoveredUtc.countdownDeadlineMs, nowUtc), 3);

    // Hypothetical legacy offset-less UTC row fails safe to 0s rather than extending banner by +5h30m
    const legacyUtc = resolveInitialResults(
        [{ cycle: 6, resultSummary: "Match tied", completedAt: "2026-12-25T14:30:00" }],
        6,
        nowUtc,
        5000
    );
    assert.equal(computeCountdownSeconds(legacyUtc.countdownDeadlineMs, nowUtc), 0);

    // Expired IST timestamp returns 0s countdown
    const expiredIst = resolveInitialResults(
        [{ cycle: 7, resultSummary: "India won by 10 runs", completedAt: "2026-12-25T19:59:50" }],
        7,
        nowUtc,
        5000
    );
    assert.equal(computeCountdownSeconds(expiredIst.countdownDeadlineMs, nowUtc), 0);
});

test("commentary resets on cycle_started, ignores late old-cycle events, and accepts active-cycle events", () => {
    const state = {
        match: { id: "demo", teamA: "India", teamB: "Australia", currentCycle: 1, currentInnings: 2, totalRuns: 10, wickets: 0, legalBalls: 6 },
        balls: [{ seq: 20, cycle: 1, innings: 2, overNumber: 0, totalRuns: 4, commentary: "Old static" }],
        activeCycle: 1,
        lastProcessedSeq: 20,
        lastScoreboardSeq: 20,
        pendingCommentaryBySeq: { 21: "Buffered stale cycle-1 commentary" }
    };

    const rollover = applyCycleStartedEvent(
        state,
        { type: "cycle_started", matchId: "demo", cycle: 2, previousCycle: 1 },
        "demo"
    );
    assert.equal(rollover.accepted, true);
    assert.equal(rollover.state.lastProcessedSeq, 20);
    assert.deepEqual(filterBallsByCycle(rollover.state.balls, rollover.state.activeCycle), []);
    assert.deepEqual(rollover.state.pendingCommentaryBySeq, {});

    // Late cycle-1 commentary arriving after cycle 2 started MUST be ignored
    const lateOld = applyCommentaryEvent(
        rollover.state,
        { type: "commentary", matchId: "demo", seq: 20, cycle: 1, commentary: "Late cycle-1 AI line" },
        "demo"
    );
    assert.equal(lateOld.applied, false);
    assert.equal(lateOld.buffered, false);

    // Late buffered-style cycle-1 commentary for unseen seq MUST also be ignored
    const lateUnseenOld = applyCommentaryEvent(
        rollover.state,
        { type: "commentary", matchId: "demo", seq: 21, cycle: 1, commentary: "Late unseen cycle-1 line" },
        "demo"
    );
    assert.equal(lateUnseenOld.applied, false);
    assert.deepEqual(lateUnseenOld.state.pendingCommentaryBySeq, {});

    // New cycle-2 ball arrives with global seq=21, then cycle-2 AI commentary updates it cleanly
    const c2Ball = applyBallEvent(
        rollover.state,
        {
            type: "ball",
            matchId: "demo",
            seq: 21,
            cycle: 2,
            innings: 1,
            overNumber: 0,
            totalRuns: 6,
            legalDelivery: true,
            commentary: "SIX!",
            scoreboard: { currentCycle: 2, currentInnings: 1, totalRuns: 6, wickets: 0, legalBalls: 1, overs: "0.1", runRate: 36.0 }
        },
        "demo"
    );
    assert.equal(c2Ball.state.lastProcessedSeq, 21);

    const c2Commentary = applyCommentaryEvent(
        c2Ball.state,
        { type: "commentary", matchId: "demo", seq: 21, cycle: 2, commentary: "Launched over mid-wicket for six!" },
        "demo"
    );
    assert.equal(c2Commentary.applied, true);
    assert.equal(filterBallsByCycle(c2Commentary.state.balls, c2Commentary.state.activeCycle)[0].commentary, "Launched over mid-wicket for six!");
    assert.equal(filterBallsByCycle(c2Commentary.state.balls, c2Commentary.state.activeCycle)[0].commentarySource, "ai");
});

test("computeChaseState handles active chase, extras, target reached, innings end, and refresh isolation", () => {
    const balls = [
        // Old cycle-1 innings-1 ball (must NOT leak into cycle-2 target)
        { seq: 1, cycle: 1, innings: 1, totalRuns: 99 },
        // Active cycle-2 innings-1 total = 120 -> target = 121
        { seq: 10, cycle: 2, innings: 1, totalRuns: 80 },
        { seq: 11, cycle: 2, innings: 1, totalRuns: 40 }
    ];

    // Hidden in first innings
    assert.equal(
        computeChaseState({
            match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 1, totalRuns: 120, wickets: 5, legalBalls: 120 },
            balls,
            activeCycle: 2
        }),
        null
    );

    // Active second innings with legal deliveries + extras (e.g. 30 runs from 18 legal balls + wides/no-balls)
    const active = computeChaseState({
        match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 2, totalRuns: 30, wickets: 1, legalBalls: 18, overs: "3.0" },
        balls,
        activeCycle: 2
    });
    assert.equal(active.target, 121);
    assert.equal(active.runsNeeded, 91);
    assert.equal(active.ballsRemaining, 102);
    assert.equal(active.requiredRunRate.toFixed(2), (91 / (102 / 6.0)).toFixed(2));
    assert.equal(active.innings2Runs, 30);
    assert.equal(active.innings2Wickets, 1);

    // Wide/no-ball adds 2 runs with same legalBalls (18) -> runsNeeded drops, ballsRemaining unchanged
    const afterExtras = computeChaseState({
        match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 2, totalRuns: 32, wickets: 1, legalBalls: 18, overs: "3.0" },
        balls,
        activeCycle: 2
    });
    assert.equal(afterExtras.runsNeeded, 89);
    assert.equal(afterExtras.ballsRemaining, 102);

    // Target reached hides tracker immediately even before activeResult arrives (no 0/negative flash)
    assert.equal(
        computeChaseState({
            match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 2, totalRuns: 121, wickets: 4, legalBalls: 95 },
            balls,
            activeCycle: 2
        }),
        null
    );

    // Active result banner hides tracker
    assert.equal(
        computeChaseState({
            match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 2, totalRuns: 90, wickets: 4, legalBalls: 95 },
            balls,
            activeCycle: 2,
            activeResult: { cycle: 2, resultSummary: "Done" }
        }),
        null
    );

    // All out (10 wickets) and 20 overs exhausted (120 legal balls) hide tracker
    assert.equal(
        computeChaseState({
            match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 2, totalRuns: 90, wickets: 10, legalBalls: 95 },
            balls,
            activeCycle: 2
        }),
        null
    );
    assert.equal(
        computeChaseState({
            match: { id: "demo", teamB: "Australia", currentCycle: 2, currentInnings: 2, totalRuns: 110, wickets: 6, legalBalls: 120 },
            balls,
            activeCycle: 2
        }),
        null
    );

    // Missing innings-1 balls never fabricates a target
    assert.equal(
        computeChaseState({
            match: { id: "demo", teamB: "Australia", currentCycle: 3, currentInnings: 2, totalRuns: 10, wickets: 0, legalBalls: 6 },
            balls,
            activeCycle: 3
        }),
        null
    );
});

test("initial load key avoids duplicate null-to-demo reload while allowing switches and retries", () => {
    const matchList = [{ id: "other" }, { id: "demo" }];

    // 1. Initial load resolves default demo match while requestedMatchId remains null
    assert.equal(pickDefaultMatchId(matchList), "demo");
    assert.equal(resolveInitialLoadTargetId(matchList, null), "demo");
    const initialKey = buildInitialLoadKey(null, 0);

    // 2. Null-to-demo derived selectedMatchId does NOT alter requestedMatchId dependency key
    assert.equal(buildInitialLoadKey(null, 0), initialKey);

    // 3. Match switching updates requestedMatchId and resolves the chosen match
    assert.equal(resolveInitialLoadTargetId(matchList, "other"), "other");
    assert.notEqual(buildInitialLoadKey("other", 0), initialKey);

    // Missing requested match falls back safely to default match
    assert.equal(resolveInitialLoadTargetId(matchList, "removed"), "demo");
    assert.equal(resolveInitialLoadTargetId([], null), null);

    // 4. Retry increments reloadTick and forces a fresh load key
    assert.notEqual(buildInitialLoadKey(null, 1), initialKey);
    assert.notEqual(buildInitialLoadKey("other", 1), buildInitialLoadKey("other", 0));
});

test("load result guard rejects StrictMode aborted calls and stale responses", () => {
    // 5. StrictMode mount #1 (requestId=1, aborted=true) vs mount #2 (requestId=2, active)
    assert.equal(shouldApplyLoadResult({ requestId: 1, activeRequestId: 2, aborted: true }), false);
    assert.equal(shouldApplyLoadResult({ requestId: 2, activeRequestId: 2, aborted: false }), true);

    // 6. Stale non-aborted response from an earlier match switch or retry is rejected
    assert.equal(shouldApplyLoadResult({ requestId: 2, activeRequestId: 3, aborted: false }), false);
    assert.equal(shouldApplyLoadResult({ requestId: 3, activeRequestId: 3, aborted: true }), false);
    assert.equal(shouldApplyLoadResult({ requestId: 3, activeRequestId: 3, aborted: false }), true);
});

test("match load error message is deployment-neutral without localhost or port references", () => {
    assert.ok(MATCH_LOAD_ERROR_MESSAGE.length > 0);
    assert.equal(/localhost|127\.0\.0\.1|8080/i.test(MATCH_LOAD_ERROR_MESSAGE), false);
});
