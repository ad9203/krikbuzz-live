export default function RecentBallsStrip({ annotatedBalls, newestSeq }) {
    if (!annotatedBalls.length) {
        return null;
    }

    const recent = annotatedBalls.slice(-12);

    return (
        <section className="panel recent-panel" aria-label="Recent deliveries">
            <div className="panel-header">
                <h3>Recent Balls</h3>
                <span className="panel-meta">Last {recent.length}</span>
            </div>
            <ol className="recent-strip">
                {recent.map((ball) => {
                    const isNew = newestSeq !== null && ball.seq === newestSeq;
                    return (
                        <li
                            key={ball.seq}
                            className={`recent-chip ball-${ball.badge.variant} ${isNew ? "chip-pop" : ""}`}
                            title={`Over ${ball.displayOverBall} — ${ball.badge.ariaLabel}`}
                            aria-label={`Over ${ball.displayOverBall}, ${ball.badge.ariaLabel}`}
                        >
                            {ball.badge.text}
                        </li>
                    );
                })}
            </ol>
        </section>
    );
}
