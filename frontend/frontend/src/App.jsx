import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { RefreshCw, AlertTriangle, Radio } from "lucide-react";
import { getAllMatches, getBallsSince } from "./services/matchService";
import { createMatchSocket } from "./services/matchSocket";
import {
    CONNECTION_STATUS,
    annotateBallsWithOverPositions,
    applyBallEvent
} from "./utils/matchState";
import ConnectionBadge from "./components/ConnectionBadge";
import ScoreboardCard from "./components/ScoreboardCard";
import RecentBallsStrip from "./components/RecentBallsStrip";
import BallFeed from "./components/BallFeed";
import "./App.css";

function pickDefaultMatchId(matchList) {
    if (!matchList.length) return null;
    const demo = matchList.find((m) => m.id === "demo");
    return demo ? demo.id : matchList[0].id;
}

export default function App() {
    const [matches, setMatches] = useState([]);
    const [selectedMatchId, setSelectedMatchId] = useState(null);
    const [matchData, setMatchData] = useState(null);
    const [balls, setBalls] = useState([]);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState("");
    const [connectionStatus, setConnectionStatus] = useState(CONNECTION_STATUS.CONNECTING);
    const [newestSeq, setNewestSeq] = useState(null);
    const [scorePulseKey, setScorePulseKey] = useState(0);
    const [reloadTick, setReloadTick] = useState(0);

    const stateRef = useRef({
        match: null,
        balls: [],
        lastProcessedSeq: 0,
        lastScoreboardSeq: 0
    });
    const socketRef = useRef(null);
    const refreshTimerRef = useRef(null);

    const scheduleSingleMatchRefresh = useCallback((matchId, seqSnapshot) => {
        if (refreshTimerRef.current !== null) return;
        refreshTimerRef.current = window.setTimeout(async () => {
            refreshTimerRef.current = null;
            try {
                const list = await getAllMatches();
                const updated = list.find((m) => m.id === matchId);
                if (!updated) return;
                // Only apply fallback REST match snapshot if no newer live WS scoreboard arrived meanwhile.
                if (stateRef.current.lastScoreboardSeq <= seqSnapshot) {
                    stateRef.current.match = updated;
                    stateRef.current.lastScoreboardSeq = stateRef.current.lastProcessedSeq;
                    setMatches(list);
                    setMatchData(updated);
                }
            } catch {
                // Keep existing state intact if background refresh fails
            }
        }, 150);
    }, []);

    // Load initial matches + selected match ball history from REST APIs
    useEffect(() => {
        const controller = new AbortController();

        const loadInitial = async () => {
            setLoading(true);
            setError("");
            setNewestSeq(null);

            try {
                const matchList = await getAllMatches(controller.signal);
                if (controller.signal.aborted) return;

                setMatches(matchList);
                const targetId = selectedMatchId && matchList.some((m) => m.id === selectedMatchId)
                    ? selectedMatchId
                    : pickDefaultMatchId(matchList);

                if (!targetId) {
                    setSelectedMatchId(null);
                    setMatchData(null);
                    setBalls([]);
                    stateRef.current = {
                        match: null,
                        balls: [],
                        lastProcessedSeq: 0,
                        lastScoreboardSeq: 0
                    };
                    setLoading(false);
                    return;
                }

                const initialMatch = matchList.find((m) => m.id === targetId);
                const history = await getBallsSince(targetId, 0, controller.signal);
                if (controller.signal.aborted) return;

                const loadedBalls = Array.isArray(history?.balls)
                    ? [...history.balls].sort((a, b) => a.seq - b.seq)
                    : [];
                const latestSeq = loadedBalls.length > 0
                    ? loadedBalls[loadedBalls.length - 1].seq
                    : 0;

                stateRef.current = {
                    match: initialMatch,
                    balls: loadedBalls,
                    lastProcessedSeq: latestSeq,
                    lastScoreboardSeq: latestSeq
                };

                setSelectedMatchId(targetId);
                setMatchData(initialMatch);
                setBalls(loadedBalls);
            } catch (err) {
                if (controller.signal.aborted || err?.code === "ERR_CANCELED") return;
                setError("Unable to reach the live match server. Make sure the backend is running on port 8080.");
                setConnectionStatus(CONNECTION_STATUS.OFFLINE);
            } finally {
                if (!controller.signal.aborted) {
                    setLoading(false);
                }
            }
        };

        loadInitial();

        return () => {
            controller.abort();
        };
    }, [selectedMatchId, reloadTick]);

    // Open exactly one WebSocket connection after initial REST snapshot loads
    useEffect(() => {
        if (loading || error || !selectedMatchId) {
            return;
        }

        const wsManager = createMatchSocket({
            matchId: selectedMatchId,
            getLastSeq: () => stateRef.current.lastProcessedSeq,
            onStatusChange: (nextStatus) => {
                setConnectionStatus(nextStatus);
            },
            onEvent: (event) => {
                const result = applyBallEvent(stateRef.current, event, selectedMatchId);
                if (!result.accepted) return;

                stateRef.current = result.state;
                setBalls(result.state.balls);
                if (result.state.match) {
                    setMatchData(result.state.match);
                    setScorePulseKey((k) => k + 1);
                }
                setNewestSeq(event.seq);

                if (result.needsScoreRefresh) {
                    scheduleSingleMatchRefresh(selectedMatchId, stateRef.current.lastScoreboardSeq);
                }
            }
        });

        socketRef.current = wsManager;

        return () => {
            if (refreshTimerRef.current !== null) {
                window.clearTimeout(refreshTimerRef.current);
                refreshTimerRef.current = null;
            }
            wsManager.dispose();
            if (socketRef.current === wsManager) {
                socketRef.current = null;
            }
        };
    }, [loading, error, selectedMatchId, reloadTick, scheduleSingleMatchRefresh]);

    const annotatedBalls = useMemo(
        () => annotateBallsWithOverPositions(balls),
        [balls]
    );

    const latestBall = annotatedBalls.length > 0
        ? annotatedBalls[annotatedBalls.length - 1]
        : null;

    const handleRetry = () => {
        setReloadTick((t) => t + 1);
    };

    const handleReconnectNow = () => {
        socketRef.current?.reconnectNow();
    };

    return (
        <div className="app-shell">
            <header className="app-header">
                <div className="header-inner">
                    <div className="brand">
                        <span className="brand-mark" aria-hidden="true">
                            <Radio size={18} />
                        </span>
                        <div>
                            <h1>Krikbuzz Live</h1>
                            <p className="brand-sub">Live Cricket Match Centre</p>
                        </div>
                    </div>

                    {matchData && !error && (
                        <ConnectionBadge status={connectionStatus} />
                    )}
                </div>

                {matches.length > 1 && (
                    <nav className="match-switcher" aria-label="Select match">
                        {matches.map((m) => (
                            <button
                                key={m.id}
                                type="button"
                                className={`match-tab ${m.id === selectedMatchId ? "match-tab-active" : ""}`}
                                onClick={() => setSelectedMatchId(m.id)}
                                aria-pressed={m.id === selectedMatchId}
                            >
                                {m.teamA} vs {m.teamB}
                            </button>
                        ))}
                    </nav>
                )}
            </header>

            <main className="app-main">
                {loading && (
                    <div className="skeleton-stack" aria-busy="true" aria-label="Loading live match">
                        <div className="skeleton-card skeleton-hero" />
                        <div className="skeleton-card skeleton-strip" />
                        <div className="skeleton-card skeleton-feed" />
                    </div>
                )}

                {!loading && error && (
                    <section className="state-card state-error" role="alert">
                        <AlertTriangle size={28} aria-hidden="true" />
                        <h2>Unable to load match</h2>
                        <p>{error}</p>
                        <button type="button" className="btn-primary" onClick={handleRetry}>
                            <RefreshCw size={16} aria-hidden="true" />
                            <span>Retry</span>
                        </button>
                    </section>
                )}

                {!loading && !error && !matchData && (
                    <section className="state-card">
                        <h2>No matches available</h2>
                        <p>There are currently no matches in the match centre.</p>
                        <button type="button" className="btn-primary" onClick={handleRetry}>
                            <RefreshCw size={16} aria-hidden="true" />
                            <span>Refresh</span>
                        </button>
                    </section>
                )}

                {!loading && !error && matchData && (
                    <>
                        {(connectionStatus === CONNECTION_STATUS.RECONNECTING ||
                            connectionStatus === CONNECTION_STATUS.OFFLINE) && (
                            <div className="connection-banner" role="status" aria-live="polite">
                                <span>
                                    {connectionStatus === CONNECTION_STATUS.RECONNECTING
                                        ? "Connection lost. Reconnecting and replaying missed deliveries..."
                                        : "You are offline. Live updates will resume when connection returns."}
                                </span>
                                <button
                                    type="button"
                                    className="btn-ghost"
                                    onClick={handleReconnectNow}
                                >
                                    Reconnect
                                </button>
                            </div>
                        )}

                        <ScoreboardCard
                            match={matchData}
                            latestBall={latestBall}
                            scorePulseKey={scorePulseKey}
                        />

                        <RecentBallsStrip
                            annotatedBalls={annotatedBalls}
                            newestSeq={newestSeq}
                        />

                        <BallFeed
                            annotatedBalls={annotatedBalls}
                            newestSeq={newestSeq}
                        />
                    </>
                )}
            </main>
        </div>
    );
}
