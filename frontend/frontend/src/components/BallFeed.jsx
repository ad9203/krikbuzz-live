import { CircleDot } from "lucide-react";

export default function BallFeed({ annotatedBalls, newestSeq }) {
    const newestFirst = [...annotatedBalls].reverse();

    return (
        <section className="panel feed-panel" aria-label="Ball-by-ball commentary">
            <div className="panel-header">
                <h3>Ball-by-Ball Commentary</h3>
                <span className="panel-meta">
                    {annotatedBalls.length} {annotatedBalls.length === 1 ? "ball" : "balls"}
                </span>
            </div>

            {newestFirst.length === 0 ? (
                <div className="empty-inline">
                    <CircleDot size={20} aria-hidden="true" />
                    <p>No deliveries recorded yet. Waiting for the first ball...</p>
                </div>
            ) : (
                <ol className="ball-timeline">
                    {newestFirst.map((ball) => {
                        const isNew = newestSeq !== null && ball.seq === newestSeq;
                        const summaryText = ball.wicket
                            ? "WICKET"
                            : ball.extraLabel
                                ? ball.extraLabel
                                : `${ball.totalRuns} ${ball.totalRuns === 1 ? "run" : "runs"}`;

                        return (
                            <li
                                key={ball.seq}
                                className={`ball-row ${ball.wicket ? "ball-row-wicket" : ""} ${isNew ? "ball-row-enter" : ""}`}
                            >
                                <div className="ball-meta-col">
                                    <span className="over-ball">{ball.displayOverBall}</span>
                                    <span className={`ball-badge ball-${ball.badge.variant}`} aria-label={ball.badge.ariaLabel}>
                                        {ball.badge.text}
                                    </span>
                                </div>
                                <div className="ball-body">
                                    <div className="ball-top-line">
                                        <span className="ball-outcome">{summaryText}</span>
                                        <span className="ball-tags">
                                            {ball.commentarySource === "ai" && (
                                                <span className="tag tag-ai" aria-label="AI generated commentary">AI</span>
                                            )}
                                            {ball.extraLabel && ball.wicket && (
                                                <span className="tag tag-extra">{ball.extraLabel}</span>
                                            )}
                                            {!ball.legalDelivery && (
                                                <span className="tag tag-illegal">Re-bowl</span>
                                            )}
                                            <span className="seq-tag">#{ball.seq}</span>
                                        </span>
                                    </div>
                                    <p className="ball-commentary">
                                        {ball.commentary || "Delivery recorded."}
                                    </p>
                                </div>
                            </li>
                        );
                    })}
                </ol>
            )}
        </section>
    );
}
