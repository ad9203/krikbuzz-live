export const CONNECTION_STATUS = {
    CONNECTING: "CONNECTING",
    LIVE: "LIVE",
    RECONNECTING: "RECONNECTING",
    OFFLINE: "OFFLINE"
};

export function getTeamsForInnings(match) {
    if (!match) {
        return { battingTeam: "", bowlingTeam: "" };
    }
    const isSecondInnings = Number(match.currentInnings) === 2;
    return isSecondInnings
        ? { battingTeam: match.teamB, bowlingTeam: match.teamA }
        : { battingTeam: match.teamA, bowlingTeam: match.teamB };
}

export function formatOvers(legalBalls) {
    const safe = Math.max(0, Number(legalBalls) || 0);
    return `${Math.floor(safe / 6)}.${safe % 6}`;
}

export function formatRunRate(match) {
    if (!match) return "0.00";
    if (typeof match.runRate === "number" && Number.isFinite(match.runRate)) {
        return match.runRate.toFixed(2);
    }
    const legalBalls = Number(match.legalBalls) || 0;
    const totalRuns = Number(match.totalRuns) || 0;
    if (legalBalls <= 0) return "0.00";
    return ((totalRuns * 6) / legalBalls).toFixed(2);
}

export function formatExtraLabel(ball) {
    if (!ball || !ball.extraType) return null;
    const map = {
        WIDE: "Wide",
        NO_BALL: "No Ball",
        BYE: "Bye",
        LEG_BYE: "Leg Bye"
    };
    const label = map[ball.extraType] || ball.extraType;
    const runs = Number(ball.extraRuns) || 0;
    return runs > 0 ? `${label} (+${runs})` : label;
}

export function getBallBadge(ball) {
    if (!ball) {
        return { text: "-", variant: "dot", ariaLabel: "Unknown delivery" };
    }
    if (ball.wicket) {
        const suffix = ball.totalRuns > 0 ? `+${ball.totalRuns}` : "";
        return {
            text: `W${suffix}`,
            variant: "wicket",
            ariaLabel: `Wicket, ${ball.totalRuns} runs`
        };
    }
    if (ball.extraType === "WIDE") {
        const text = ball.extraRuns > 1 ? `Wd+${ball.extraRuns}` : "Wd";
        return { text, variant: "extra", ariaLabel: `Wide ball, ${ball.totalRuns} runs` };
    }
    if (ball.extraType === "NO_BALL") {
        const text = ball.batterRuns > 0 ? `Nb+${ball.batterRuns}` : "Nb";
        return { text, variant: "extra", ariaLabel: `No ball, ${ball.totalRuns} total runs` };
    }
    if (ball.extraType === "BYE") {
        return { text: `${ball.extraRuns}B`, variant: "extra", ariaLabel: `${ball.extraRuns} byes` };
    }
    if (ball.extraType === "LEG_BYE") {
        return { text: `${ball.extraRuns}Lb`, variant: "extra", ariaLabel: `${ball.extraRuns} leg byes` };
    }
    if (ball.batterRuns === 6) {
        return { text: "6", variant: "six", ariaLabel: "Six runs" };
    }
    if (ball.batterRuns === 4) {
        return { text: "4", variant: "four", ariaLabel: "Four runs" };
    }
    if (ball.totalRuns === 0) {
        return { text: "0", variant: "dot", ariaLabel: "Dot ball" };
    }
    return {
        text: String(ball.totalRuns),
        variant: "runs",
        ariaLabel: `${ball.totalRuns} ${ball.totalRuns === 1 ? "run" : "runs"}`
    };
}

/**
 * Sorts balls ascending by seq, deduplicates, and computes cricket over.ball labels
 * (illegal deliveries keep the current legal ball count in the over).
 */
export function annotateBallsWithOverPositions(balls) {
    if (!Array.isArray(balls) || balls.length === 0) {
        return [];
    }

    const bySeq = new Map();
    for (const ball of balls) {
        if (ball && Number.isInteger(ball.seq)) {
            bySeq.set(ball.seq, ball);
        }
    }

    const sorted = Array.from(bySeq.values()).sort((a, b) => a.seq - b.seq);
    let prevKey = null;
    let legalInOver = 0;

    return sorted.map((ball) => {
        const cycle = ball.cycle ?? null;
        const innings = ball.innings ?? 1;
        const overNumber = ball.overNumber ?? 0;
        const key = `${cycle ?? "?"}:${innings}:${overNumber}`;

        if (key !== prevKey) {
            // If cycle wasn't present on legacy replay balls and seq jumps across cycles,
            // reset whenever innings or over changes or legal count already hit 6.
            legalInOver = 0;
            prevKey = key;
        } else if (ball.legalDelivery && legalInOver >= 6) {
            legalInOver = 0;
        }

        if (ball.legalDelivery) {
            legalInOver += 1;
        }

        return {
            ...ball,
            displayOverBall: `${overNumber}.${legalInOver}`,
            badge: getBallBadge(ball),
            extraLabel: formatExtraLabel(ball)
        };
    });
}

export const MAX_PENDING_COMMENTARY = 50;
export const RESULT_TRANSITION_DELAY_MS = 5000;

/**
 * Filters deliveries to the active cycle while preserving global seq values.
 * Legacy ball objects without cycle default to cycle 1.
 */
export function filterBallsByCycle(balls, activeCycle) {
    if (!Array.isArray(balls) || balls.length === 0) {
        return [];
    }
    const targetCycle = Number.isInteger(activeCycle) && activeCycle > 0 ? activeCycle : 1;
    return balls.filter((ball) => (ball?.cycle ?? 1) === targetCycle);
}

/**
 * Handles a type="cycle_started" WebSocket event:
 * - Updates activeCycle and resets the visible match scoreboard to 0/0.
 * - Preserves global lastProcessedSeq / lastScoreboardSeq and unseen events.
 */
export function applyCycleStartedEvent(state, event, activeMatchId) {
    if (!event || event.type !== "cycle_started") {
        return { accepted: false, state };
    }
    if (event.matchId !== activeMatchId) {
        return { accepted: false, state };
    }
    const nextCycle = Number(event.cycle);
    if (!Number.isInteger(nextCycle) || nextCycle <= 0) {
        return { accepted: false, state };
    }
    const currentCycle = Number.isInteger(state.activeCycle) && state.activeCycle > 0
        ? state.activeCycle
        : (state.match?.currentCycle ?? 1);
    if (nextCycle <= currentCycle) {
        return { accepted: false, state };
    }

    const nextMatch = state.match
        ? {
              ...state.match,
              currentCycle: nextCycle,
              currentInnings: 1,
              totalRuns: 0,
              wickets: 0,
              legalBalls: 0,
              overs: "0.0",
              runRate: 0
          }
        : null;

    return {
        accepted: true,
        state: {
            ...state,
            match: nextMatch,
            activeCycle: nextCycle,
            // Drop any buffered commentary from the previous cycle so it cannot leak into the new cycle.
            pendingCommentaryBySeq: {}
            // Intentionally preserve balls, lastProcessedSeq, and lastScoreboardSeq for global replay.
        }
    };
}

/**
 * Deduplicates and orders match cycle results newest-first (cycle DESC).
 */
export function mergeMatchResults(existing, incoming, maxItems = 10) {
    const byCycle = new Map();
    if (Array.isArray(existing)) {
        for (const item of existing) {
            if (item && Number.isInteger(item.cycle)) {
                byCycle.set(item.cycle, item);
            }
        }
    }
    if (Array.isArray(incoming)) {
        for (const item of incoming) {
            if (item && Number.isInteger(item.cycle)) {
                byCycle.set(item.cycle, item);
            }
        }
    } else if (incoming && Number.isInteger(incoming.cycle)) {
        byCycle.set(incoming.cycle, incoming);
    }

    return Array.from(byCycle.values())
        .sort((a, b) => b.cycle - a.cycle)
        .slice(0, Math.max(1, maxItems));
}

export function computeCountdownSeconds(deadlineMs, nowMs = Date.now()) {
    if (!Number.isFinite(deadlineMs) || deadlineMs <= 0) {
        return 0;
    }
    const remaining = deadlineMs - nowMs;
    if (remaining <= 0) {
        return 0;
    }
    return Math.ceil(remaining / 1000);
}

/**
 * Recovers active completed-cycle banner and compact history strictly from persisted REST results.
 * Never fabricates a result when results is empty.
 */
/**
 * Parses an ISO-8601 timestamp consistently as UTC.
 * Offset-less timestamps (e.g. backend LocalDateTime serialized under UTC) are treated as UTC
 * so countdown timers do not skew on non-UTC browsers.
 */
export function parseUtcTimestampMs(raw) {
    if (typeof raw !== "string") return NaN;
    const trimmed = raw.trim();
    if (!trimmed) return NaN;
    const hasZone = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(trimmed);
    return Date.parse(hasZone ? trimmed : `${trimmed}Z`);
}

/**
 * Parses a persisted match-result timestamp matching the backend's current IST contract:
 * - Explicit Z or numeric offset timestamps (e.g. future UTC Instant migration) keep their exact zone.
 * - Offset-less timestamps (backend LocalDateTime under Asia/Kolkata) are interpreted as +05:30.
 *   Note: match_cycle_results was introduced in Phase 8.4.2 (no pre-baseline rows), and if a
 *   hypothetical legacy offset-less UTC row were passed, remaining time clamps safely to 0s
 *   instead of inflating the countdown by +5h30m.
 */
export function parsePersistedIstTimestampMs(raw) {
    if (typeof raw !== "string") return NaN;
    const trimmed = raw.trim();
    if (!trimmed) return NaN;
    const hasZone = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(trimmed);
    return Date.parse(hasZone ? trimmed : `${trimmed}+05:30`);
}

export function resolveInitialResults(
    results,
    matchCurrentCycle,
    nowMs = Date.now(),
    delayMs = RESULT_TRANSITION_DELAY_MS
) {
    const ordered = mergeMatchResults([], results);
    if (ordered.length === 0) {
        return { activeResult: null, countdownDeadlineMs: 0, recentResults: [] };
    }
    const latest = ordered[0];
    if (Number.isInteger(matchCurrentCycle) && latest.cycle === matchCurrentCycle) {
        const completedMs = latest.completedAt ? parsePersistedIstTimestampMs(latest.completedAt) : NaN;
        const activeDeadline = Number.isFinite(completedMs) && (completedMs + delayMs > nowMs)
            ? completedMs + delayMs
            : 0;
        return {
            activeResult: latest,
            countdownDeadlineMs: activeDeadline,
            recentResults: ordered.slice(1)
        };
    }
    return {
        activeResult: null,
        countdownDeadlineMs: 0,
        recentResults: ordered
    };
}

/**
 * Applies an incoming WebSocket ball event to the current client state.
 * Guarantees:
 * - Only events for the active match with type === "ball" and seq > lastProcessedSeq are applied.
 * - Scoreboard is only updated when event.scoreboard is present and event.seq > lastScoreboardSeq.
 * - Attaches any buffered AI commentary that arrived before this ball event.
 * - Returns accepted: false when duplicate/stale/irrelevant.
 */
export function applyBallEvent(state, event, activeMatchId) {
    if (!event || event.type !== "ball") {
        return { accepted: false, needsScoreRefresh: false, state };
    }
    if (event.matchId !== activeMatchId) {
        return { accepted: false, needsScoreRefresh: false, state };
    }
    if (!Number.isInteger(event.seq) || event.seq <= state.lastProcessedSeq) {
        return { accepted: false, needsScoreRefresh: false, state };
    }

    const pending = state.pendingCommentaryBySeq || {};
    const bufferedCommentary = pending[event.seq];
    const enrichedEvent = bufferedCommentary
        ? { ...event, commentary: bufferedCommentary, commentarySource: "ai" }
        : event;

    let nextPending = pending;
    if (bufferedCommentary) {
        nextPending = { ...pending };
        delete nextPending[event.seq];
    }

    const nextBalls = [...state.balls, enrichedEvent].sort((a, b) => a.seq - b.seq);
    const nextLastProcessedSeq = event.seq;

    let nextMatch = state.match;
    let nextLastScoreboardSeq = state.lastScoreboardSeq;
    const previousCycle = Number.isInteger(state.activeCycle) && state.activeCycle > 0
        ? state.activeCycle
        : (state.match?.currentCycle ?? 1);
    let nextActiveCycle = previousCycle;
    let needsScoreRefresh = false;

    const eventCycle = Number(event.scoreboard?.currentCycle ?? event.cycle);
    if (Number.isInteger(eventCycle) && eventCycle > nextActiveCycle) {
        nextActiveCycle = eventCycle;
        // Clear any uncommitted buffered commentary from an earlier cycle on replay rollover.
        nextPending = {};
    }

    if (event.scoreboard && event.seq > state.lastScoreboardSeq) {
        const sb = event.scoreboard;
        nextMatch = state.match
            ? {
                  ...state.match,
                  currentCycle: sb.currentCycle ?? nextActiveCycle,
                  currentInnings: sb.currentInnings ?? state.match.currentInnings,
                  totalRuns: sb.totalRuns ?? state.match.totalRuns,
                  wickets: sb.wickets ?? state.match.wickets,
                  legalBalls: sb.legalBalls ?? state.match.legalBalls,
                  overs: sb.overs ?? formatOvers(sb.legalBalls ?? state.match.legalBalls),
                  runRate: typeof sb.runRate === "number" ? sb.runRate : state.match.runRate
              }
            : null;
        nextLastScoreboardSeq = event.seq;
    } else if (!event.scoreboard) {
        needsScoreRefresh = true;
    }

    return {
        accepted: true,
        needsScoreRefresh,
        state: {
            match: nextMatch,
            balls: nextBalls,
            activeCycle: nextActiveCycle,
            lastProcessedSeq: nextLastProcessedSeq,
            lastScoreboardSeq: nextLastScoreboardSeq,
            pendingCommentaryBySeq: nextPending
        }
    };
}

/**
 * Applies an incoming type="commentary" event without altering scoreboard totals,
 * lastProcessedSeq, lastScoreboardSeq, or ball ordering.
 * Buffers a bounded number of events if commentary arrives before its matching ball.
 */
export function applyCommentaryEvent(state, event, activeMatchId) {
    if (!event || event.type !== "commentary") {
        return { applied: false, buffered: false, state };
    }
    if (event.matchId !== activeMatchId) {
        return { applied: false, buffered: false, state };
    }
    const activeCycle = Number.isInteger(state.activeCycle) && state.activeCycle > 0
        ? state.activeCycle
        : (state.match?.currentCycle ?? 1);
    if (Number.isInteger(event.cycle) && event.cycle !== activeCycle) {
        return { applied: false, buffered: false, state };
    }
    if (!Number.isInteger(event.seq) || event.seq <= 0) {
        return { applied: false, buffered: false, state };
    }
    const text = typeof event.commentary === "string" ? event.commentary.trim() : "";
    if (!text) {
        return { applied: false, buffered: false, state };
    }

    const idx = state.balls.findIndex((b) => b.seq === event.seq);
    if (idx !== -1) {
        const existing = state.balls[idx];
        if (existing.commentarySource === "ai" && existing.commentary === text) {
            return { applied: false, buffered: false, state };
        }
        const nextBalls = state.balls.slice();
        nextBalls[idx] = { ...existing, commentary: text, commentarySource: "ai" };
        return {
            applied: true,
            buffered: false,
            state: {
                ...state,
                balls: nextBalls
            }
        };
    }

    const prevPending = state.pendingCommentaryBySeq || {};
    if (prevPending[event.seq] === text) {
        return { applied: false, buffered: false, state };
    }
    const nextPending = { ...prevPending, [event.seq]: text };
    const keys = Object.keys(nextPending);
    if (keys.length > MAX_PENDING_COMMENTARY) {
        keys.sort((a, b) => Number(a) - Number(b));
        while (keys.length > MAX_PENDING_COMMENTARY) {
            const dropKey = keys.shift();
            delete nextPending[dropKey];
        }
    }

    return {
        applied: true,
        buffered: true,
        state: {
            ...state,
            pendingCommentaryBySeq: nextPending
        }
    };
}

export function computeReconnectDelayMs(attempt) {
    const safeAttempt = Math.max(0, attempt);
    return Math.min(1000 * Math.pow(2, safeAttempt), 15000);
}

/**
 * Computes authoritative second-innings chase metrics from persisted innings-1 balls
 * and the current scoreboard snapshot. Returns null when not in an active chase
 * (innings 1, missing innings-1 data, result displayed, target reached, all out, or overs complete).
 */
export function computeChaseState({
    match,
    balls,
    activeCycle,
    activeResult = null,
    oversPerInnings = 20
}) {
    if (!match || activeResult) {
        return null;
    }
    if (Number(match.currentInnings) !== 2) {
        return null;
    }

    const targetCycle = Number.isInteger(activeCycle) && activeCycle > 0
        ? activeCycle
        : (Number.isInteger(match.currentCycle) && match.currentCycle > 0 ? match.currentCycle : 1);

    const innings1Balls = filterBallsByCycle(balls, targetCycle)
        .filter((b) => Number(b?.innings) === 1);
    if (innings1Balls.length === 0) {
        return null;
    }

    const innings1Runs = innings1Balls.reduce((sum, b) => sum + (Number(b?.totalRuns) || 0), 0);
    const target = innings1Runs + 1;
    const innings2Runs = Math.max(0, Number(match.totalRuns) || 0);
    const innings2Wickets = Math.max(0, Number(match.wickets) || 0);
    const innings2LegalBalls = Math.max(0, Number(match.legalBalls) || 0);
    const maxLegalBalls = Math.max(1, Number(oversPerInnings) || 20) * 6;

    if (innings2Runs >= target || innings2Wickets >= 10 || innings2LegalBalls >= maxLegalBalls) {
        return null;
    }

    const runsNeeded = Math.max(0, target - innings2Runs);
    const ballsRemaining = Math.max(0, maxLegalBalls - innings2LegalBalls);
    const requiredRunRate = ballsRemaining > 0 ? runsNeeded / (ballsRemaining / 6.0) : 0;

    return {
        cycle: targetCycle,
        battingTeam: match.teamB || "Chasing team",
        target,
        runsNeeded,
        ballsRemaining,
        requiredRunRate,
        innings2Runs,
        innings2Wickets,
        overs: match.overs ?? formatOvers(innings2LegalBalls)
    };
}

export const MATCH_LOAD_ERROR_MESSAGE =
    "Unable to reach the live match server. Please try again in a moment.";

export function pickDefaultMatchId(matchList) {
    if (!Array.isArray(matchList) || matchList.length === 0) return null;
    const demo = matchList.find((m) => m.id === "demo");
    return demo ? demo.id : matchList[0].id;
}

/**
 * Resolves which match ID initial loading should fetch without coupling the effect
 * dependency array to derived `selectedMatchId` (prevents duplicate null -> default load).
 */
export function resolveInitialLoadTargetId(matchList, requestedMatchId) {
    if (!Array.isArray(matchList) || matchList.length === 0) {
        return null;
    }
    if (requestedMatchId && matchList.some((m) => m.id === requestedMatchId)) {
        return requestedMatchId;
    }
    return pickDefaultMatchId(matchList);
}

/**
 * Guards async match-load state updates against aborted requests (including React StrictMode)
 * and stale responses arriving after a match switch or retry.
 */
export function shouldApplyLoadResult({ requestId, activeRequestId, aborted }) {
    return !aborted && requestId === activeRequestId;
}

/**
 * Simulates the minimal loadInitial dependency key so null -> default selection
 * stays unchanged while match switching and retry trigger fresh loads.
 */
export function buildInitialLoadKey(requestedMatchId, reloadTick) {
    return `${requestedMatchId ?? "__default__"}:${Number(reloadTick) || 0}`;
}
