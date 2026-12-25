import { useCallback, useEffect, useRef, useState } from "react";
import {
    Activity,
    AlertTriangle,
    ArrowLeft,
    Play,
    RefreshCw,
    ShieldCheck,
    Square,
    StepForward
} from "lucide-react";
import {
    DEFAULT_SIMULATOR_MATCH_ID,
    controlSimulator,
    getSimulatorStatus
} from "../services/adminService";
import {
    ADMIN_POLL_INTERVAL_MS,
    canExecuteAction,
    formatLastTick,
    mapAdminError,
    normalizeSimulatorStatus
} from "../utils/adminState";

export default function AdminDashboard({
    matchId = DEFAULT_SIMULATOR_MATCH_ID,
    onBackToLive,
    onUnauthorized,
    onForbidden
}) {
    const [status, setStatus] = useState(null);
    const [loading, setLoading] = useState(true);
    const [refreshing, setRefreshing] = useState(false);
    const [actionInFlight, setActionInFlight] = useState(null);
    const [confirmStop, setConfirmStop] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");

    const mountedRef = useRef(true);
    const pollAbortRef = useRef(null);
    const pollTimerRef = useRef(null);
    const requestSeqRef = useRef(0);
    const haltedRef = useRef(false);
    const actionInFlightRef = useRef(null);

    const stopPolling = useCallback(() => {
        if (pollTimerRef.current !== null) {
            window.clearInterval(pollTimerRef.current);
            pollTimerRef.current = null;
        }
        if (pollAbortRef.current) {
            pollAbortRef.current.abort();
            pollAbortRef.current = null;
        }
    }, []);

    const handleFailure = useCallback((err) => {
        const mapped = mapAdminError(err);
        if (mapped.kind === "unauthorized") {
            haltedRef.current = true;
            stopPolling();
            onUnauthorized?.(mapped.message);
            return;
        }
        if (mapped.kind === "forbidden") {
            haltedRef.current = true;
            stopPolling();
            onForbidden?.(mapped.message);
            return;
        }
        setError(mapped.message);
    }, [stopPolling, onUnauthorized, onForbidden]);

    const fetchStatus = useCallback(async ({ showSpinner = false } = {}) => {
        if (haltedRef.current || !mountedRef.current) return;

        if (pollAbortRef.current) {
            pollAbortRef.current.abort();
        }
        const controller = new AbortController();
        pollAbortRef.current = controller;
        const reqId = ++requestSeqRef.current;

        if (showSpinner) {
            setRefreshing(true);
        }

        try {
            const raw = await getSimulatorStatus(matchId, controller.signal);
            if (!mountedRef.current || controller.signal.aborted || reqId !== requestSeqRef.current) {
                return;
            }
            setStatus(normalizeSimulatorStatus(raw));
            setError("");
        } catch (err) {
            if (!mountedRef.current || controller.signal.aborted || err?.code === "ERR_CANCELED") {
                return;
            }
            if (reqId !== requestSeqRef.current) return;
            handleFailure(err);
        } finally {
            if (mountedRef.current && reqId === requestSeqRef.current) {
                setLoading(false);
                setRefreshing(false);
            }
            if (pollAbortRef.current === controller) {
                pollAbortRef.current = null;
            }
        }
    }, [matchId, handleFailure]);

    useEffect(() => {
        mountedRef.current = true;
        haltedRef.current = false;

        // Defer initial fetch by one tick so React StrictMode cancels the first attempt
        // cleanly and react-hooks/set-state-in-effect stays satisfied.
        const initialTimer = window.setTimeout(() => {
            if (mountedRef.current && !haltedRef.current) {
                fetchStatus();
            }
        }, 0);
        pollTimerRef.current = window.setInterval(() => {
            if (!haltedRef.current && actionInFlightRef.current === null) {
                fetchStatus();
            }
        }, ADMIN_POLL_INTERVAL_MS);

        return () => {
            mountedRef.current = false;
            window.clearTimeout(initialTimer);
            stopPolling();
        };
    }, [fetchStatus, stopPolling]);

    const runAction = async (action) => {
        if (haltedRef.current || actionInFlightRef.current !== null) return;
        actionInFlightRef.current = action;
        setConfirmStop(false);
        setNotice("");
        setError("");
        setActionInFlight(action);

        // Cancel any overlapping poll so stale status cannot overwrite action response.
        if (pollAbortRef.current) {
            pollAbortRef.current.abort();
            pollAbortRef.current = null;
        }
        const reqId = ++requestSeqRef.current;

        try {
            const raw = await controlSimulator(matchId, action);
            if (!mountedRef.current || reqId !== requestSeqRef.current) return;
            const nextStatus = normalizeSimulatorStatus(raw);
            setStatus(nextStatus);

            if (action === "start") {
                setNotice("Simulator started.");
            } else if (action === "stop") {
                setNotice("Simulator stopped cleanly.");
            } else if (action === "step") {
                const seqText = nextStatus?.lastBall?.seq ? ` (seq #${nextStatus.lastBall.seq})` : "";
                setNotice(`Generated one delivery${seqText}.`);
            }
        } catch (err) {
            if (!mountedRef.current || reqId !== requestSeqRef.current) return;
            handleFailure(err);
            return;
        } finally {
            actionInFlightRef.current = null;
            if (mountedRef.current) {
                setActionInFlight(null);
            }
        }

        // Immediate fresh status read after action completes.
        if (mountedRef.current && !haltedRef.current) {
            fetchStatus();
        }
    };

    const busy = actionInFlight !== null;
    const canStart = canExecuteAction("start", status, busy);
    const canStop = canExecuteAction("stop", status, busy);
    const canStep = canExecuteAction("step", status, busy);

    return (
        <section className="panel admin-dashboard" aria-label="Admin simulator dashboard">
            <div className="admin-header-row">
                <div>
                    <div className="admin-badge">
                        <ShieldCheck size={14} aria-hidden="true" />
                        <span>Admin Console</span>
                    </div>
                    <h2 className="admin-title">Demo Simulator Control</h2>
                    <p className="panel-meta">Match: {matchId} • Auto-refreshes every 5s</p>
                </div>
                <button
                    type="button"
                    className="btn-ghost admin-back-btn"
                    onClick={onBackToLive}
                >
                    <ArrowLeft size={15} aria-hidden="true" />
                    <span>Back to Live Match</span>
                </button>
            </div>

            {error && (
                <div className="inline-feedback feedback-error admin-alert" role="alert">
                    <AlertTriangle size={15} aria-hidden="true" />
                    <span>{error}</span>
                </div>
            )}

            {notice && !error && (
                <p className="inline-feedback admin-notice" role="status" aria-live="polite">
                    {notice}
                </p>
            )}

            {loading && !status && (
                <div className="admin-loading" aria-busy="true">
                    Loading simulator status...
                </div>
            )}

            {status && (
                <>
                    <div className="admin-pills">
                        <span className={`admin-pill ${status.enabled ? "pill-ok" : "pill-warn"}`}>
                            {status.enabled ? "Enabled" : "Disabled"}
                        </span>
                        <span className={`admin-pill ${status.running ? "pill-live" : "pill-muted"}`}>
                            <Activity size={13} aria-hidden="true" />
                            <span>{status.running ? "Running" : "Stopped"}</span>
                        </span>
                        {status.tickInProgress && (
                            <span className="admin-pill pill-warn">Tick in progress</span>
                        )}
                        {status.transitionPending && (
                            <span className="admin-pill pill-warn">Cycle transition wait</span>
                        )}
                    </div>

                    <dl className="admin-status-grid">
                        <div className="stat-tile">
                            <dt>Cycle / Innings</dt>
                            <dd>C{status.currentCycle} • Inn {status.currentInnings}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Score</dt>
                            <dd>{status.totalRuns}/{status.wickets}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Overs</dt>
                            <dd>{status.overs}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Run Rate</dt>
                            <dd>{status.runRate.toFixed(2)}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Latest Seq</dt>
                            <dd>#{status.latestSeq}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Generated</dt>
                            <dd>{status.generatedCount}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Errors</dt>
                            <dd>{status.errorCount}</dd>
                        </div>
                        <div className="stat-tile">
                            <dt>Last Tick</dt>
                            <dd>{formatLastTick(status.lastTickAt)}</dd>
                        </div>
                    </dl>

                    <p className="admin-config-note">
                        Interval: {status.intervalMs} ms • Cycle delay: {status.cycleTransitionDelayMs} ms • Overs/innings: {status.oversPerInnings}
                    </p>

                    {status.lastError && (
                        <div className="admin-last-error" role="status">
                            <strong>Latest error:</strong> {status.lastError}
                        </div>
                    )}

                    <div className="admin-actions">
                        <button
                            type="button"
                            className="btn-primary admin-btn"
                            disabled={!canStart}
                            onClick={() => runAction("start")}
                        >
                            <Play size={15} aria-hidden="true" />
                            <span>{actionInFlight === "start" ? "Starting..." : "Start"}</span>
                        </button>

                        <button
                            type="button"
                            className="btn-danger admin-btn"
                            disabled={!canStop}
                            onClick={() => setConfirmStop(true)}
                        >
                            <Square size={14} aria-hidden="true" />
                            <span>{actionInFlight === "stop" ? "Stopping..." : "Stop"}</span>
                        </button>

                        <button
                            type="button"
                            className="btn-subtle admin-btn"
                            disabled={!canStep}
                            title={status.running ? "Pause simulator to step manually" : "Generate one delivery"}
                            onClick={() => runAction("step")}
                        >
                            <StepForward size={15} aria-hidden="true" />
                            <span>{actionInFlight === "step" ? "Stepping..." : "Step (+1 Ball)"}</span>
                        </button>

                        <button
                            type="button"
                            className="btn-ghost admin-btn"
                            disabled={busy || refreshing}
                            onClick={() => fetchStatus({ showSpinner: true })}
                        >
                            <RefreshCw size={14} aria-hidden="true" />
                            <span>{refreshing ? "Refreshing..." : "Refresh"}</span>
                        </button>
                    </div>

                    {confirmStop && (
                        <div className="admin-confirm" role="alertdialog" aria-label="Confirm stopping simulator">
                            <span>Stop the live demo simulator? Any in-flight delivery will finish safely.</span>
                            <div className="admin-confirm-actions">
                                <button
                                    type="button"
                                    className="btn-danger"
                                    disabled={busy}
                                    onClick={() => runAction("stop")}
                                >
                                    Confirm Stop
                                </button>
                                <button
                                    type="button"
                                    className="btn-ghost"
                                    disabled={busy}
                                    onClick={() => setConfirmStop(false)}
                                >
                                    Cancel
                                </button>
                            </div>
                        </div>
                    )}

                    {status.running && (
                        <p className="muted-note admin-step-hint">
                            Manual Step is disabled while the simulator is running.
                        </p>
                    )}
                </>
            )}
        </section>
    );
}
