import { Target } from "lucide-react";

export default function RunChaseTracker({ chase }) {
    if (!chase) {
        return null;
    }

    const runWord = chase.runsNeeded === 1 ? "run" : "runs";
    const ballWord = chase.ballsRemaining === 1 ? "ball" : "balls";

    return (
        <section className="chase-tracker" aria-label="Live run chase tracker" aria-live="polite">
            <div className="chase-header">
                <span className="chase-summary">
                    <Target size={15} aria-hidden="true" />
                    <span>
                        <strong>{chase.battingTeam}</strong> need <strong>{chase.runsNeeded}</strong> {runWord} in{" "}
                        <strong>{chase.ballsRemaining}</strong> {ballWord}
                    </span>
                </span>
                <span className="chase-score-pill">
                    {chase.innings2Runs}/{chase.innings2Wickets} ({chase.overs})
                </span>
            </div>

            <dl className="chase-grid">
                <div className="chase-tile">
                    <dt>Target</dt>
                    <dd>{chase.target}</dd>
                </div>
                <div className="chase-tile">
                    <dt>Runs Needed</dt>
                    <dd>{chase.runsNeeded}</dd>
                </div>
                <div className="chase-tile">
                    <dt>Balls Left</dt>
                    <dd>{chase.ballsRemaining}</dd>
                </div>
                <div className="chase-tile">
                    <dt>Req. Rate</dt>
                    <dd>{chase.requiredRunRate.toFixed(2)}</dd>
                </div>
            </dl>
        </section>
    );
}
