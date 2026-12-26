import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { RefreshCw, AlertTriangle, Radio, ShieldCheck, LogIn } from "lucide-react";
import { getAllMatches, getBallsSince, getMatchResults } from "./services/matchService";
import { getAuthToken } from "./services/api";
import { getMe, logout as authLogout } from "./services/authService";
import { getLeaderboard, getMyPredictions } from "./services/predictionService";
import { getChatHistory } from "./services/chatService";
import { createMatchSocket } from "./services/matchSocket";
import {
    CONNECTION_STATUS,
    MATCH_LOAD_ERROR_MESSAGE,
    RESULT_TRANSITION_DELAY_MS,
    annotateBallsWithOverPositions,
    applyBallEvent,
    applyCommentaryEvent,
    applyCycleStartedEvent,
    buildInitialLoadKey,
    computeChaseState,
    computeCountdownSeconds,
    filterBallsByCycle,
    mergeMatchResults,
    resolveInitialLoadTargetId,
    resolveInitialResults,
    shouldApplyLoadResult
} from "./utils/matchState";
import {
    buildChatLoadKey,
    isChatHistoryLoading,
    mergeChatMessage,
    normalizeChatHistory,
    shouldApplyChatLoadResult
} from "./utils/chatState";
import { canAccessAdminDashboard } from "./utils/adminState";
import ConnectionBadge from "./components/ConnectionBadge";
import ResultBanner from "./components/ResultBanner";
import ScoreboardCard from "./components/ScoreboardCard";
import RunChaseTracker from "./components/RunChaseTracker";
import RecentBallsStrip from "./components/RecentBallsStrip";
import PredictionsPanel from "./components/PredictionsPanel";
import LeaderboardCard from "./components/LeaderboardCard";
import FanChatPanel from "./components/FanChatPanel";
import AskMatchPanel from "./components/AskMatchPanel";
import AdminDashboard from "./components/AdminDashboard";
import BallFeed from "./components/BallFeed";
import "./App.css";

export default function App() {
    const [matches, setMatches] = useState([]);
    const [requestedMatchId, setRequestedMatchId] = useState(null);
    const [selectedMatchId, setSelectedMatchId] = useState(null);
    const [matchData, setMatchData] = useState(null);
    const [balls, setBalls] = useState([]);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState("");
    const [connectionStatus, setConnectionStatus] = useState(CONNECTION_STATUS.CONNECTING);
    const [newestSeq, setNewestSeq] = useState(null);
    const [scorePulseKey, setScorePulseKey] = useState(0);
    const [reloadTick, setReloadTick] = useState(0);

    const [user, setUser] = useState(null);
    const [activeView, setActiveView] = useState("live");
    const [adminNotice, setAdminNotice] = useState("");
    const [predictions, setPredictions] = useState([]);
    const [loadingPredictions, setLoadingPredictions] = useState(false);
    const [leaderboard, setLeaderboard] = useState([]);
    const [loadingLeaderboard, setLoadingLeaderboard] = useState(false);
    const [leaderboardError, setLeaderboardError] = useState("");
    const [chatMessages, setChatMessages] = useState([]);
    const [chatLoadedKey, setChatLoadedKey] = useState("");
    const [chatLoadError, setChatLoadError] = useState("");
    const [activeCycle, setActiveCycle] = useState(1);
    const [activeResult, setActiveResult] = useState(null);
    const [recentResults, setRecentResults] = useState([]);
    const [countdownDeadlineMs, setCountdownDeadlineMs] = useState(0);
    const [nowMs, setNowMs] = useState(() => Date.now());

    const activeChatKeyRef = useRef("");
    const activeLoadIdRef = useRef(0);
    const activeResultRef = useRef(null);
    const loadingChat = isChatHistoryLoading({
        loading,
        error,
        selectedMatchId,
        reloadTick,
        chatLoadedKey,
        activeCycle
    });

    const stateRef = useRef({
        match: null,
        balls: [],
        activeCycle: 1,
        lastProcessedSeq: 0,
        lastScoreboardSeq: 0,
        pendingCommentaryBySeq: {}
    });
    const userRef = useRef(null);
    const socketRef = useRef(null);
    const refreshTimerRef = useRef(null);

    useEffect(() => {
        userRef.current = user;
    }, [user]);

    useEffect(() => {
        activeResultRef.current = activeResult;
    }, [activeResult]);

    useEffect(() => {
        if (!countdownDeadlineMs) return;
        const timer = window.setInterval(() => {
            const current = Date.now();
            setNowMs(current);
            if (current >= countdownDeadlineMs) {
                window.clearInterval(timer);
            }
        }, 250);
        return () => window.clearInterval(timer);
    }, [countdownDeadlineMs]);

    const countdownSeconds = computeCountdownSeconds(countdownDeadlineMs, nowMs);

    // Restore authenticated user session if a token already exists
    useEffect(() => {
        if (!getAuthToken()) return;
        const controller = new AbortController();
        getMe(controller.signal)
            .then((profile) => {
                if (!controller.signal.aborted) {
                    setUser(profile);
                }
            })
            .catch(() => {
                if (!controller.signal.aborted) {
                    authLogout();
                    setUser(null);
                }
            });
        return () => controller.abort();
    }, []);

    const refreshLeaderboard = useCallback(async (matchId, signal) => {
        if (!matchId) return;
        setLoadingLeaderboard(true);
        setLeaderboardError("");
        try {
            const data = await getLeaderboard(matchId, signal);
            if (!signal?.aborted) {
                setLeaderboard(Array.isArray(data) ? data : []);
            }
        } catch (err) {
            if (!signal?.aborted && err?.code !== "ERR_CANCELED") {
                setLeaderboardError("Unable to load leaderboard.");
            }
        } finally {
            if (!signal?.aborted) {
                setLoadingLeaderboard(false);
            }
        }
    }, []);

    const refreshMyPredictions = useCallback(async (matchId, signal) => {
        if (!matchId || userRef.current?.role !== "FAN") {
            setPredictions([]);
            return;
        }
        setLoadingPredictions(true);
        try {
            const data = await getMyPredictions(matchId, signal);
            if (!signal?.aborted) {
                setPredictions(Array.isArray(data) ? data : []);
            }
        } catch (err) {
            if (!signal?.aborted && err?.code !== "ERR_CANCELED") {
                setPredictions([]);
            }
        } finally {
            if (!signal?.aborted) {
                setLoadingPredictions(false);
            }
        }
    }, []);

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

    // Load initial matches + requested match ball history from REST APIs.
    // Depends on `requestedMatchId` (explicit selection / null default) rather than
    // derived `selectedMatchId` so resolving null -> "demo" never triggers a duplicate load.
    useEffect(() => {
        const controller = new AbortController();
        const requestId = ++activeLoadIdRef.current;
        const canApply = () => shouldApplyLoadResult({
            requestId,
            activeRequestId: activeLoadIdRef.current,
            aborted: controller.signal.aborted
        });
        void buildInitialLoadKey(requestedMatchId, reloadTick);

        const loadInitial = async () => {
            setLoading(true);
            setError("");
            setNewestSeq(null);

            try {
                const matchList = await getAllMatches(controller.signal);
                if (!canApply()) return;

                setMatches(matchList);
                const targetId = resolveInitialLoadTargetId(matchList, requestedMatchId);

                if (!targetId) {
                    setSelectedMatchId(null);
                    setMatchData(null);
                    setBalls([]);
                    setActiveCycle(1);
                    setActiveResult(null);
                    setRecentResults([]);
                    setCountdownDeadlineMs(0);
                    stateRef.current = {
                        match: null,
                        balls: [],
                        activeCycle: 1,
                        lastProcessedSeq: 0,
                        lastScoreboardSeq: 0,
                        pendingCommentaryBySeq: {}
                    };
                    setLoading(false);
                    return;
                }

                const initialMatch = matchList.find((m) => m.id === targetId);
                const [history, resultsData] = await Promise.all([
                    getBallsSince(targetId, 0, controller.signal),
                    getMatchResults(targetId, 10, controller.signal).catch(() => [])
                ]);
                if (!canApply()) return;

                const loadedBalls = Array.isArray(history?.balls)
                    ? [...history.balls].sort((a, b) => a.seq - b.seq)
                    : [];
                const latestSeq = loadedBalls.length > 0
                    ? loadedBalls[loadedBalls.length - 1].seq
                    : 0;
                const initialCycle = Number.isInteger(initialMatch?.currentCycle) && initialMatch.currentCycle > 0
                    ? initialMatch.currentCycle
                    : 1;
                const resolvedResults = resolveInitialResults(
                    resultsData,
                    initialCycle,
                    Date.now(),
                    RESULT_TRANSITION_DELAY_MS
                );

                stateRef.current = {
                    match: initialMatch,
                    balls: loadedBalls,
                    activeCycle: initialCycle,
                    lastProcessedSeq: latestSeq,
                    lastScoreboardSeq: latestSeq,
                    pendingCommentaryBySeq: {}
                };

                setSelectedMatchId(targetId);
                setMatchData(initialMatch);
                setActiveCycle(initialCycle);
                setBalls(loadedBalls);
                setActiveResult(resolvedResults.activeResult);
                setRecentResults(resolvedResults.recentResults);
                setCountdownDeadlineMs(resolvedResults.countdownDeadlineMs);
                setNowMs(Date.now());
            } catch (err) {
                if (!canApply() || err?.code === "ERR_CANCELED") return;
                setError(MATCH_LOAD_ERROR_MESSAGE);
                setConnectionStatus(CONNECTION_STATUS.OFFLINE);
            } finally {
                if (canApply()) {
                    setLoading(false);
                }
            }
        };

        loadInitial();

        return () => {
            controller.abort();
        };
    }, [requestedMatchId, reloadTick]);

    // Load leaderboard whenever active match changes
    useEffect(() => {
        if (loading || error || !selectedMatchId) return;
        const controller = new AbortController();
        getLeaderboard(selectedMatchId, controller.signal)
            .then((data) => {
                if (!controller.signal.aborted) {
                    setLeaderboard(Array.isArray(data) ? data : []);
                    setLeaderboardError("");
                }
            })
            .catch((err) => {
                if (!controller.signal.aborted && err?.code !== "ERR_CANCELED") {
                    setLeaderboardError("Unable to load leaderboard.");
                }
            })
            .finally(() => {
                if (!controller.signal.aborted) {
                    setLoadingLeaderboard(false);
                }
            });
        return () => controller.abort();
    }, [loading, error, selectedMatchId, reloadTick]);

    // Load chat history whenever active match, active cycle, or explicit reload changes
    useEffect(() => {
        const requestKey = buildChatLoadKey(selectedMatchId, reloadTick, activeCycle);
        if (loading || error || !requestKey) {
            activeChatKeyRef.current = "";
            return;
        }
        activeChatKeyRef.current = requestKey;
        const controller = new AbortController();
        getChatHistory(selectedMatchId, controller.signal)
            .then((data) => {
                if (shouldApplyChatLoadResult({
                    requestKey,
                    activeKey: activeChatKeyRef.current,
                    aborted: controller.signal.aborted
                })) {
                    setChatMessages(normalizeChatHistory(data, stateRef.current.activeCycle));
                    setChatLoadError("");
                }
            })
            .catch((err) => {
                if (err?.code === "ERR_CANCELED") return;
                if (shouldApplyChatLoadResult({
                    requestKey,
                    activeKey: activeChatKeyRef.current,
                    aborted: controller.signal.aborted
                })) {
                    setChatLoadError("Unable to load chat history.");
                }
            })
            .finally(() => {
                if (shouldApplyChatLoadResult({
                    requestKey,
                    activeKey: activeChatKeyRef.current,
                    aborted: controller.signal.aborted
                })) {
                    setChatLoadedKey(requestKey);
                }
            });
        return () => {
            controller.abort();
            if (activeChatKeyRef.current === requestKey) {
                activeChatKeyRef.current = "";
            }
        };
    }, [loading, error, selectedMatchId, reloadTick, activeCycle]);

    // Load authenticated fan's predictions whenever match or user changes
    useEffect(() => {
        if (loading || error || !selectedMatchId || user?.role !== "FAN") {
            return;
        }
        const controller = new AbortController();
        getMyPredictions(selectedMatchId, controller.signal)
            .then((data) => {
                if (!controller.signal.aborted) {
                    setPredictions(Array.isArray(data) ? data : []);
                }
            })
            .catch((err) => {
                if (!controller.signal.aborted && err?.code !== "ERR_CANCELED") {
                    setPredictions([]);
                }
            })
            .finally(() => {
                if (!controller.signal.aborted) {
                    setLoadingPredictions(false);
                }
            });
        return () => controller.abort();
    }, [loading, error, selectedMatchId, user, reloadTick]);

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
                if (event?.type === "prediction_update" && event.matchId === selectedMatchId) {
                    refreshLeaderboard(selectedMatchId);
                    if (userRef.current?.role === "FAN") {
                        refreshMyPredictions(selectedMatchId);
                    }
                    return;
                }

                if (event?.type === "match_result" && event.matchId === selectedMatchId) {
                    const currentNow = Date.now();
                    setActiveResult(event);
                    setRecentResults((prev) => prev.filter((r) => r.cycle !== event.cycle));
                    setCountdownDeadlineMs(currentNow + RESULT_TRANSITION_DELAY_MS);
                    setNowMs(currentNow);
                    return;
                }

                if (event?.type === "cycle_started" && event.matchId === selectedMatchId) {
                    const cycleResult = applyCycleStartedEvent(stateRef.current, event, selectedMatchId);
                    if (cycleResult.accepted) {
                        stateRef.current = cycleResult.state;
                        const finishedResult = activeResultRef.current;
                        if (finishedResult) {
                            setRecentResults((prev) => mergeMatchResults(prev, finishedResult));
                        }
                        setActiveResult(null);
                        setCountdownDeadlineMs(0);
                        setActiveCycle(cycleResult.state.activeCycle);
                        setMatchData(cycleResult.state.match);
                        setChatMessages([]);
                        setChatLoadError("");
                        setNewestSeq(null);
                        setScorePulseKey((k) => k + 1);
                    }
                    return;
                }

                if (event?.type === "chat" && event.matchId === selectedMatchId) {
                    setChatMessages((prev) => mergeChatMessage(prev, event, selectedMatchId, stateRef.current.activeCycle));
                    return;
                }

                if (event?.type === "commentary" && event.matchId === selectedMatchId) {
                    const commentaryResult = applyCommentaryEvent(stateRef.current, event, selectedMatchId);
                    if (commentaryResult.applied) {
                        stateRef.current = commentaryResult.state;
                        if (!commentaryResult.buffered) {
                            setBalls(commentaryResult.state.balls);
                        }
                    }
                    return;
                }

                const result = applyBallEvent(stateRef.current, event, selectedMatchId);
                if (!result.accepted) return;

                const previousCycle = stateRef.current.activeCycle;
                stateRef.current = result.state;
                setBalls(result.state.balls);
                if (result.state.activeCycle !== previousCycle) {
                    setActiveCycle(result.state.activeCycle);
                    setChatMessages([]);
                    setChatLoadError("");
                    const finishedResult = activeResultRef.current;
                    if (finishedResult) {
                        setRecentResults((prev) => mergeMatchResults(prev, finishedResult));
                    }
                    setActiveResult(null);
                    setCountdownDeadlineMs(0);
                }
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
    }, [loading, error, selectedMatchId, reloadTick, scheduleSingleMatchRefresh, refreshLeaderboard, refreshMyPredictions]);

    const recentCycleAnnotatedBalls = useMemo(
        () => annotateBallsWithOverPositions(filterBallsByCycle(balls, activeCycle)),
        [balls, activeCycle]
    );

    const chaseState = useMemo(
        () => computeChaseState({
            match: matchData,
            balls,
            activeCycle,
            activeResult
        }),
        [matchData, balls, activeCycle, activeResult]
    );

    const latestBall = recentCycleAnnotatedBalls.length > 0
        ? recentCycleAnnotatedBalls[recentCycleAnnotatedBalls.length - 1]
        : null;

    const handleRetry = () => {
        setReloadTick((t) => t + 1);
    };

    const handleReconnectNow = () => {
        socketRef.current?.reconnectNow();
    };

    const isAdmin = canAccessAdminDashboard(user);
    const showingAdmin = activeView === "admin" && isAdmin;

    const scrollToSignIn = () => {
        setActiveView("live");
        window.setTimeout(() => {
            const el = document.getElementById("auth-section");
            if (el) {
                el.scrollIntoView({ behavior: "smooth", block: "center" });
            }
        }, 0);
    };

    const handleAdminUnauthorized = useCallback((message) => {
        authLogout();
        setUser(null);
        setPredictions([]);
        setActiveView("live");
        setAdminNotice(message || "Your session has expired. Please sign in again.");
    }, []);

    const handleAdminForbidden = useCallback((message) => {
        setActiveView("live");
        setAdminNotice(message || "Admin access is required to view or control the simulator.");
        if (getAuthToken()) {
            getMe()
                .then((profile) => setUser(profile))
                .catch(() => {
                    authLogout();
                    setUser(null);
                    setPredictions([]);
                });
        }
    }, []);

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

                    <div className="header-actions">
                        {isAdmin && (
                            <button
                                type="button"
                                className={`header-nav-btn ${showingAdmin ? "header-nav-btn-active" : ""}`}
                                onClick={() => {
                                    setAdminNotice("");
                                    setActiveView((v) => (v === "admin" ? "live" : "admin"));
                                }}
                                aria-pressed={showingAdmin}
                            >
                                <ShieldCheck size={14} aria-hidden="true" />
                                <span>{showingAdmin ? "Live Match" : "Admin"}</span>
                            </button>
                        )}
                        {!user && !loading && !error && (
                            <button
                                type="button"
                                className="header-nav-btn"
                                onClick={scrollToSignIn}
                            >
                                <LogIn size={14} aria-hidden="true" />
                                <span>Sign in</span>
                            </button>
                        )}
                        {matchData && !error && (
                            <ConnectionBadge status={connectionStatus} />
                        )}
                    </div>
                </div>

                {matches.length > 1 && (
                    <nav className="match-switcher" aria-label="Select match">
                        {matches.map((m) => (
                            <button
                                key={m.id}
                                type="button"
                                className={`match-tab ${m.id === selectedMatchId ? "match-tab-active" : ""}`}
                                onClick={() => {
                                    setRequestedMatchId(m.id);
                                    setSelectedMatchId(m.id);
                                    setPredictions([]);
                                    setLeaderboard([]);
                                    setChatMessages([]);
                                    setChatLoadError("");
                                    setActiveResult(null);
                                    setRecentResults([]);
                                    setCountdownDeadlineMs(0);
                                }}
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

                {!loading && !error && matchData && showingAdmin && (
                    <AdminDashboard
                        matchId={selectedMatchId || "demo"}
                        onBackToLive={() => setActiveView("live")}
                        onUnauthorized={handleAdminUnauthorized}
                        onForbidden={handleAdminForbidden}
                    />
                )}

                {!loading && !error && matchData && !showingAdmin && (
                    <>
                        {adminNotice && (
                            <div className="connection-banner" role="alert">
                                <span>{adminNotice}</span>
                                <button
                                    type="button"
                                    className="btn-ghost"
                                    onClick={() => setAdminNotice("")}
                                >
                                    Dismiss
                                </button>
                            </div>
                        )}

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

                        <ResultBanner
                            activeResult={activeResult}
                            countdownSeconds={countdownSeconds}
                            recentResults={recentResults}
                        />

                        <ScoreboardCard
                            match={matchData}
                            latestBall={latestBall}
                            scorePulseKey={scorePulseKey}
                        />

                        <RunChaseTracker chase={chaseState} />

                        <RecentBallsStrip
                            annotatedBalls={recentCycleAnnotatedBalls}
                            newestSeq={newestSeq}
                        />

                        <PredictionsPanel
                            match={matchData}
                            annotatedBalls={recentCycleAnnotatedBalls}
                            user={user}
                            predictions={predictions}
                            loadingPredictions={loadingPredictions}
                            onAuthenticated={(authenticatedUser) => setUser(authenticatedUser)}
                            onLogout={() => {
                                authLogout();
                                setUser(null);
                                setPredictions([]);
                                setActiveView("live");
                            }}
                            onPredictionSubmitted={(saved) => {
                                setPredictions((prev) => [saved, ...prev.filter((p) => p.id !== saved.id)]);
                                refreshLeaderboard(selectedMatchId);
                            }}
                        />

                        <LeaderboardCard
                            entries={leaderboard}
                            loading={loadingLeaderboard}
                            error={leaderboardError}
                            currentUserId={user?.id ?? null}
                        />

                        <AskMatchPanel
                            key={selectedMatchId}
                            matchId={selectedMatchId}
                            user={user}
                        />

                        <FanChatPanel
                            matchId={selectedMatchId}
                            messages={chatMessages}
                            loading={loadingChat}
                            loadError={chatLoadError}
                            user={user}
                            onMessageSent={(saved) => {
                                setChatMessages((prev) => mergeChatMessage(prev, saved, selectedMatchId, stateRef.current.activeCycle));
                            }}
                        />

                        <BallFeed
                            annotatedBalls={recentCycleAnnotatedBalls}
                            newestSeq={newestSeq}
                        />
                    </>
                )}
            </main>
        </div>
    );
}
