import { useMemo, useState } from "react";
import { Lock, CheckCircle2, Target } from "lucide-react";
import { submitPrediction } from "../services/predictionService";
import {
    PREDICTION_BUCKETS,
    MAX_OVERS_PER_INNINGS,
    findPredictionForOver,
    formatPredictionPoints,
    formatPredictionStatus,
    getDefaultTargetOver,
    isTargetOverLocked
} from "../utils/predictionState";
import AuthBar from "./AuthBar";

export default function PredictionsPanel({
    match,
    annotatedBalls,
    user,
    predictions,
    loadingPredictions,
    onAuthenticated,
    onLogout,
    onPredictionSubmitted
}) {
    const defaultOver = useMemo(
        () => getDefaultTargetOver(match, annotatedBalls, MAX_OVERS_PER_INNINGS),
        [match, annotatedBalls]
    );

    const [customOver, setCustomOver] = useState(null);
    const [selectedBucket, setSelectedBucket] = useState("6-10");
    const [submitting, setSubmitting] = useState(false);
    const [feedback, setFeedback] = useState(null);

    const targetInnings = Number(match?.currentInnings) || 1;
    const latestCycle = useMemo(() => {
        for (let i = annotatedBalls.length - 1; i >= 0; i--) {
            if (typeof annotatedBalls[i].cycle === "number") {
                return annotatedBalls[i].cycle;
            }
        }
        return null;
    }, [annotatedBalls]);

    const targetOver = customOver !== null ? customOver : (defaultOver ?? 0);
    const overLocked = isTargetOverLocked(match, targetInnings, targetOver, annotatedBalls, MAX_OVERS_PER_INNINGS);
    const existingForOver = findPredictionForOver(predictions, targetInnings, targetOver, latestCycle);
    const isFan = user?.role === "FAN";
    const canSubmit = Boolean(isFan && !overLocked && !existingForOver && !submitting && defaultOver !== null);

    const handleSubmit = async (e) => {
        e.preventDefault();
        if (!canSubmit) return;

        setSubmitting(true);
        setFeedback(null);
        try {
            const saved = await submitPrediction(match.id, {
                innings: targetInnings,
                over: targetOver,
                bucket: selectedBucket
            });
            setFeedback({
                type: "success",
                text: `Locked in ${saved.bucket} runs for Innings ${saved.innings}, Over ${saved.over}.`
            });
            onPredictionSubmitted?.(saved);
        } catch (err) {
            setFeedback({
                type: "error",
                text: err?.response?.data?.message || "Could not submit prediction. Please try again."
            });
        } finally {
            setSubmitting(false);
        }
    };

    const recentPredictions = predictions.slice(0, 6);

    return (
        <section id="auth-section" className="panel predictions-panel" aria-label="Over predictions">
            <div className="panel-header">
                <h3 className="panel-title-icon">
                    <Target size={16} aria-hidden="true" />
                    <span>Predict the Over</span>
                </h3>
                <span className="panel-meta">Exact +10 • Adjacent +3</span>
            </div>

            <AuthBar user={user} onAuthenticated={onAuthenticated} onLogout={onLogout} />

            {user && !isFan && (
                <p className="inline-feedback feedback-warn">
                    Predictions are restricted to FAN accounts. Sign in with a FAN account to participate.
                </p>
            )}

            <form className="predict-form" onSubmit={handleSubmit}>
                <div className="predict-target-row">
                    <label className="target-over-field">
                        <span>Target Over (Innings {targetInnings})</span>
                        <input
                            type="number"
                            min={0}
                            max={MAX_OVERS_PER_INNINGS - 1}
                            value={targetOver}
                            onChange={(e) => {
                                const val = Number.parseInt(e.target.value, 10);
                                setCustomOver(Number.isNaN(val) ? 0 : Math.max(0, Math.min(MAX_OVERS_PER_INNINGS - 1, val)));
                                setFeedback(null);
                            }}
                            aria-label="Target over number"
                        />
                    </label>

                    <div className="target-status">
                        {existingForOver ? (
                            <span className="lock-pill lock-submitted">
                                <CheckCircle2 size={13} aria-hidden="true" />
                                Submitted: {existingForOver.bucket}
                            </span>
                        ) : overLocked ? (
                            <span className="lock-pill lock-closed">
                                <Lock size={13} aria-hidden="true" />
                                Locked
                            </span>
                        ) : (
                            <span className="lock-pill lock-open">Open before first ball</span>
                        )}
                    </div>
                </div>

                <div className="bucket-grid" role="radiogroup" aria-label="Run bucket prediction">
                    {PREDICTION_BUCKETS.map((b) => {
                        const active = selectedBucket === b.value;
                        return (
                            <button
                                key={b.value}
                                type="button"
                                role="radio"
                                aria-checked={active}
                                className={`bucket-btn ${active ? "bucket-btn-active" : ""}`}
                                onClick={() => setSelectedBucket(b.value)}
                                disabled={submitting}
                            >
                                <strong>{b.value}</strong>
                                <span>runs</span>
                            </button>
                        );
                    })}
                </div>

                <button type="submit" className="btn-primary predict-submit" disabled={!canSubmit}>
                    {submitting
                        ? "Submitting..."
                        : existingForOver
                            ? `Predicted ${existingForOver.bucket}`
                            : overLocked
                                ? `Over ${targetOver} locked`
                                : !user
                                    ? "Sign in as FAN to predict"
                                    : !isFan
                                        ? "FAN account required"
                                        : `Predict ${selectedBucket} for Over ${targetOver}`}
                </button>
            </form>

            {feedback && (
                <p
                    className={`inline-feedback ${feedback.type === "error" ? "feedback-error" : "feedback-success"}`}
                    role={feedback.type === "error" ? "alert" : "status"}
                >
                    {feedback.text}
                </p>
            )}

            {user && isFan && (
                <div className="my-predictions">
                    <div className="panel-header compact-header">
                        <h4>Your Predictions</h4>
                        <span className="panel-meta">
                            {loadingPredictions ? "Loading..." : `${predictions.length} total`}
                        </span>
                    </div>

                    {loadingPredictions ? (
                        <p className="muted-note">Loading your predictions...</p>
                    ) : recentPredictions.length === 0 ? (
                        <p className="muted-note">No predictions yet for this match. Pick an upcoming over above!</p>
                    ) : (
                        <ul className="prediction-list">
                            {recentPredictions.map((p) => (
                                <li key={p.id} className="prediction-row">
                                    <div>
                                        <span className="pred-over">
                                            Inn {p.innings} • Over {p.over}
                                        </span>
                                        <span className="pred-pick">
                                            Pick: <strong>{p.bucket}</strong>
                                            {p.status === "SETTLED" && (
                                                <> • Actual: <strong>{p.actualRuns}</strong> ({p.actualBucket})</>
                                            )}
                                            {" • "}
                                            <span>{formatPredictionStatus(p)}</span>
                                        </span>
                                    </div>
                                    <span
                                        className={`pred-pts ${
                                            p.status === "PENDING"
                                                ? "pts-pending"
                                                : p.status === "VOID"
                                                    ? "pts-miss"
                                                    : p.points === 10
                                                        ? "pts-exact"
                                                        : p.points === 3
                                                            ? "pts-adjacent"
                                                            : "pts-miss"
                                        }`}
                                    >
                                        {formatPredictionPoints(p)}
                                    </span>
                                </li>
                            ))}
                        </ul>
                    )}
                </div>
            )}
        </section>
    );
}
