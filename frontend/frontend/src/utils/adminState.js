export const ADMIN_POLL_INTERVAL_MS = 5000;

export function canAccessAdminDashboard(user) {
    return Boolean(user && user.role === "ADMIN");
}

export function normalizeSimulatorStatus(raw) {
    if (!raw || typeof raw !== "object") {
        return null;
    }
    return {
        matchId: raw.matchId ?? "demo",
        action: raw.action ?? "status",
        enabled: Boolean(raw.enabled),
        running: Boolean(raw.running),
        tickInProgress: Boolean(raw.tickInProgress),
        transitionPending: Boolean(raw.transitionPending),
        nextCycleAt: raw.nextCycleAt ?? null,
        cycleTransitionDelayMs: Number.isFinite(Number(raw.cycleTransitionDelayMs))
            ? Number(raw.cycleTransitionDelayMs)
            : 0,
        intervalMs: Number.isFinite(Number(raw.intervalMs)) ? Number(raw.intervalMs) : 0,
        oversPerInnings: Number.isFinite(Number(raw.oversPerInnings)) ? Number(raw.oversPerInnings) : 20,
        currentCycle: Number.isFinite(Number(raw.currentCycle)) ? Number(raw.currentCycle) : 1,
        currentInnings: Number.isFinite(Number(raw.currentInnings)) ? Number(raw.currentInnings) : 1,
        totalRuns: Number.isFinite(Number(raw.totalRuns)) ? Number(raw.totalRuns) : 0,
        wickets: Number.isFinite(Number(raw.wickets)) ? Number(raw.wickets) : 0,
        legalBalls: Number.isFinite(Number(raw.legalBalls)) ? Number(raw.legalBalls) : 0,
        overs: typeof raw.overs === "string" ? raw.overs : "0.0",
        runRate: Number.isFinite(Number(raw.runRate)) ? Number(raw.runRate) : 0,
        latestSeq: Number.isFinite(Number(raw.latestSeq)) ? Number(raw.latestSeq) : 0,
        generatedCount: Number.isFinite(Number(raw.generatedCount)) ? Number(raw.generatedCount) : 0,
        errorCount: Number.isFinite(Number(raw.errorCount)) ? Number(raw.errorCount) : 0,
        lastTickAt: raw.lastTickAt ?? null,
        lastError: typeof raw.lastError === "string" && raw.lastError.trim() ? raw.lastError.trim() : null,
        lastBall: raw.lastBall ?? null
    };
}

export function canExecuteAction(action, status, busy) {
    if (busy || !status) return false;
    if (action === "start") {
        return status.enabled && !status.running;
    }
    if (action === "stop") {
        return status.running || status.tickInProgress;
    }
    if (action === "step") {
        // Manual step is allowed only when the simulator is paused.
        return !status.running;
    }
    return false;
}

export function formatLastTick(isoString) {
    if (!isoString) return "Never";
    const ms = Date.parse(isoString);
    if (!Number.isFinite(ms)) return "Unknown";
    return new Date(ms).toLocaleTimeString([], {
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit"
    });
}

export function mapAdminError(err) {
    if (err?.code === "ECONNABORTED" || err?.code === "ETIMEDOUT") {
        return {
            kind: "error",
            message: "Simulator request timed out. Please try refreshing status."
        };
    }

    const status = err?.response?.status;
    const serverMessage = err?.response?.data?.message;

    if (status === 401) {
        return {
            kind: "unauthorized",
            message: "Your session has expired. Please sign in again."
        };
    }
    if (status === 403) {
        return {
            kind: "forbidden",
            message: "Admin access is required to view or control the simulator."
        };
    }
    if (status === 409) {
        return {
            kind: "error",
            message: serverMessage || "Simulator is disabled via server configuration."
        };
    }
    if (status === 404) {
        return {
            kind: "error",
            message: serverMessage || "Demo match was not found."
        };
    }
    if (status === 400) {
        return {
            kind: "error",
            message: serverMessage || "Invalid simulator action."
        };
    }
    return {
        kind: "error",
        message: "Unable to reach the simulator API. Check backend status and retry."
    };
}
