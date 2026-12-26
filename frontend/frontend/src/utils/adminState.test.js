import test from "node:test";
import assert from "node:assert/strict";
import {
    ADMIN_POLL_INTERVAL_MS,
    canAccessAdminDashboard,
    canExecuteAction,
    formatLastTick,
    mapAdminError,
    normalizeSimulatorStatus
} from "./adminState.js";

test("canAccessAdminDashboard allows only ADMIN role", () => {
    assert.equal(ADMIN_POLL_INTERVAL_MS, 5000);
    assert.equal(canAccessAdminDashboard({ id: 1, role: "ADMIN" }), true);
    assert.equal(canAccessAdminDashboard({ id: 2, role: "FAN" }), false);
    assert.equal(canAccessAdminDashboard({ id: 3, role: "admin" }), false);
    assert.equal(canAccessAdminDashboard(null), false);
    assert.equal(canAccessAdminDashboard(undefined), false);
    assert.equal(canAccessAdminDashboard({}), false);
});

test("canExecuteAction enforces enabled, running, and busy constraints", () => {
    const paused = { enabled: true, running: false, tickInProgress: false };
    const running = { enabled: true, running: true, tickInProgress: false };
    const disabled = { enabled: false, running: false, tickInProgress: false };

    assert.equal(canExecuteAction("start", paused, false), true);
    assert.equal(canExecuteAction("stop", paused, false), false);
    assert.equal(canExecuteAction("step", paused, false), true);

    assert.equal(canExecuteAction("start", running, false), false);
    assert.equal(canExecuteAction("stop", running, false), true);
    assert.equal(canExecuteAction("step", running, false), false);

    assert.equal(canExecuteAction("start", disabled, false), false);
    assert.equal(canExecuteAction("step", disabled, false), true);

    assert.equal(canExecuteAction("start", paused, true), false);
    assert.equal(canExecuteAction("stop", running, true), false);
    assert.equal(canExecuteAction("step", paused, true), false);
    assert.equal(canExecuteAction("start", null, false), false);
});

test("normalizeSimulatorStatus preserves all telemetry fields with safe defaults", () => {
    assert.equal(normalizeSimulatorStatus(null), null);
    const normalized = normalizeSimulatorStatus({
        matchId: "demo",
        action: "step",
        enabled: true,
        running: false,
        tickInProgress: false,
        transitionPending: true,
        nextCycleAt: "2026-12-25T10:00:05Z",
        cycleTransitionDelayMs: 5000,
        intervalMs: 2500,
        oversPerInnings: 20,
        currentCycle: 2,
        currentInnings: 1,
        totalRuns: 45,
        wickets: 2,
        legalBalls: 30,
        overs: "5.0",
        runRate: 9.0,
        latestSeq: 220,
        generatedCount: 15,
        errorCount: 1,
        lastTickAt: "2026-12-25T10:00:00Z",
        lastError: "Transient timeout",
        lastBall: { seq: 220 }
    });

    assert.equal(normalized.enabled, true);
    assert.equal(normalized.running, false);
    assert.equal(normalized.transitionPending, true);
    assert.equal(normalized.currentCycle, 2);
    assert.equal(normalized.totalRuns, 45);
    assert.equal(normalized.latestSeq, 220);
    assert.equal(normalized.generatedCount, 15);
    assert.equal(normalized.errorCount, 1);
    assert.equal(normalized.lastError, "Transient timeout");
    assert.equal(normalized.lastBall.seq, 220);

    const blankErr = normalizeSimulatorStatus({ lastError: "   " });
    assert.equal(blankErr.lastError, null);
});

test("mapAdminError classifies 401, 403, 409, 404, 400, timeouts, and network errors", () => {
    assert.equal(mapAdminError({ response: { status: 401 } }).kind, "unauthorized");
    assert.equal(mapAdminError({ response: { status: 403 } }).kind, "forbidden");
    assert.equal(mapAdminError({ response: { status: 409, data: { message: "Disabled" } } }).message, "Disabled");
    assert.equal(mapAdminError({ response: { status: 404 } }).kind, "error");
    assert.equal(mapAdminError({ response: { status: 400 } }).kind, "error");
    assert.match(mapAdminError({ code: "ECONNABORTED" }).message, /timed out/i);
    assert.match(mapAdminError({ code: "ETIMEDOUT" }).message, /timed out/i);
    assert.match(mapAdminError(new Error("offline")).message, /Unable to reach/i);
});

test("formatLastTick handles null and invalid timestamps", () => {
    assert.equal(formatLastTick(null), "Never");
    assert.equal(formatLastTick("not-a-date"), "Unknown");
    assert.notEqual(formatLastTick("2026-12-25T10:00:00Z"), "Never");
});
