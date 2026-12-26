import { formatOvers, formatRunRate, getTeamsForInnings } from "../utils/matchState";

export default function ScoreboardCard({ match, latestBall, scorePulseKey }) {
    const { battingTeam, bowlingTeam } = getTeamsForInnings(match);
    const overs = match.overs ?? formatOvers(match.legalBalls);
    const runRate = formatRunRate(match);
    const latestBadge = latestBall?.badge;

    return (
        <section
            className="scoreboard-card"
            aria-label={`${battingTeam} versus ${bowlingTeam} scoreboard`}
        >
            <div className="scoreboard-top">
                <div className="match-pills">
                    <span className="status-pill">
                        <span className="live-dot" aria-hidden="true" />
                        {match.status}
                    </span>
                    <span className="innings-pill">
                        Innings {match.currentInnings}
                    </span>
                </div>
                <span className="match-id-label">Match: {match.id}</span>
            </div>

            <div className="matchup-row">
                <div className="team-block team-batting">
                    <span className="team-role">Batting</span>
                    <h2 className="team-name">{battingTeam}</h2>
                </div>
                <span className="vs-divider" aria-hidden="true">vs</span>
                <div className="team-block team-bowling">
                    <span className="team-role">Bowling</span>
                    <p className="team-name">{bowlingTeam}</p>
                </div>
            </div>

            <div className="score-hero" aria-live="polite" aria-atomic="true">
                <div
                    key={scorePulseKey}
                    className={`score-figure ${scorePulseKey > 0 ? "score-pulse" : ""}`}
                >
                    <span className="runs">{match.totalRuns}</span>
                    <span className="slash">/</span>
                    <span className="wickets">{match.wickets}</span>
                </div>
                <div className="score-overs">
                    <span className="overs-value">{overs}</span>
                    <span className="overs-label">overs</span>
                </div>
            </div>

            <dl className="stats-grid">
                <div className="stat-tile">
                    <dt>Overs</dt>
                    <dd>{overs}</dd>
                </div>
                <div className="stat-tile">
                    <dt>Run Rate</dt>
                    <dd>{runRate}</dd>
                </div>
                <div className="stat-tile">
                    <dt>Legal Balls</dt>
                    <dd>{match.legalBalls}</dd>
                </div>
                <div className="stat-tile">
                    <dt>Last Ball</dt>
                    <dd>
                        {latestBadge ? (
                            <span className={`mini-badge ball-${latestBadge.variant}`}>
                                {latestBadge.text}
                            </span>
                        ) : (
                            "—"
                        )}
                    </dd>
                </div>
            </dl>
        </section>
    );
}
