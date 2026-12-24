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
    let needsScoreRefresh = false;

    if (event.scoreboard && event.seq > state.lastScoreboardSeq) {
        const sb = event.scoreboard;
        nextMatch = state.match
            ? {
                  ...state.match,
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
