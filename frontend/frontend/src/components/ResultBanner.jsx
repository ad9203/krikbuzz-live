import { Trophy, Clock, History } from "lucide-react";

export default function ResultBanner({ activeResult, countdownSeconds, recentResults }) {
    if (!activeResult && (!Array.isArray(recentResults) || recentResults.length === 0)) {
        return null;
    }

    return (
        <>
            {activeResult && (
                <section
                    className="result-banner"
                    role="status"
                    aria-live="polite"
                    aria-label={`Cycle ${activeResult.cycle} match result`}
                >
                    <div className="result-banner-top">
                        <span className="result-pill">
                            <Trophy size={14} aria-hidden="true" />
                            <span>Cycle {activeResult.cycle} Result</span>
                        </span>
                        <span className="result-countdown">
                            <Clock size={14} aria-hidden="true" />
                            <span>
                                {countdownSeconds > 0
                                    ? `Next cycle in ${countdownSeconds}s`
                                    : "Starting next cycle..."}
                            </span>
                        </span>
                    </div>

                    <h2 className="result-summary-text">{activeResult.resultSummary}</h2>

                    <dl className="result-scores">
                        <div className="result-score-row">
                            <dt>{activeResult.teamA}</dt>
                            <dd>
                                <strong>{activeResult.innings1Runs}/{activeResult.innings1Wickets}</strong>
                                <span className="result-overs"> ({activeResult.innings1Overs} ov)</span>
                            </dd>
                        </div>
                        <div className="result-score-row">
                            <dt>{activeResult.teamB}</dt>
                            <dd>
                                <strong>{activeResult.innings2Runs}/{activeResult.innings2Wickets}</strong>
                                <span className="result-overs"> ({activeResult.innings2Overs} ov)</span>
                            </dd>
                        </div>
                    </dl>
                </section>
            )}

            {Array.isArray(recentResults) && recentResults.length > 0 && (
                <section className="panel recent-results-panel" aria-label="Recent completed cycle results">
                    <div className="panel-header">
                        <h3 className="recent-results-heading">
                            <History size={15} aria-hidden="true" />
                            <span>Recent Results</span>
                        </h3>
                        <span className="panel-meta">
                            Last {Math.min(recentResults.length, 3)}
                        </span>
                    </div>
                    <ul className="recent-results-list">
                        {recentResults.slice(0, 3).map((res) => (
                            <li key={res.cycle} className="recent-result-item">
                                <span className="recent-result-cycle">C{res.cycle}</span>
                                <span className="recent-result-summary">{res.resultSummary}</span>
                                <span className="recent-result-score">
                                    {res.innings1Runs}/{res.innings1Wickets} vs {res.innings2Runs}/{res.innings2Wickets}
                                </span>
                            </li>
                        ))}
                    </ul>
                </section>
            )}
        </>
    );
}
