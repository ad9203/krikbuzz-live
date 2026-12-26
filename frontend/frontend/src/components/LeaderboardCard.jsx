import { Trophy } from "lucide-react";
import { normalizeLeaderboard } from "../utils/predictionState";

export default function LeaderboardCard({ entries, loading, error, currentUserId }) {
    const ranked = normalizeLeaderboard(entries);

    return (
        <section className="panel leaderboard-panel" aria-label="Prediction leaderboard">
            <div className="panel-header">
                <h3 className="panel-title-icon">
                    <Trophy size={16} aria-hidden="true" />
                    <span>Leaderboard</span>
                </h3>
                <span className="panel-meta">
                    {ranked.length} {ranked.length === 1 ? "fan" : "fans"}
                </span>
            </div>

            {loading && <p className="muted-note">Loading standings...</p>}
            {!loading && error && (
                <p className="inline-feedback feedback-error" role="alert">
                    {error}
                </p>
            )}
            {!loading && !error && ranked.length === 0 && (
                <p className="muted-note">No predictions settled yet. Be the first on the board!</p>
            )}

            {!loading && !error && ranked.length > 0 && (
                <div className="leaderboard-table-wrap">
                    <table className="leaderboard-table">
                        <thead>
                            <tr>
                                <th scope="col">#</th>
                                <th scope="col">Fan</th>
                                <th scope="col" className="num">Pts</th>
                                <th scope="col" className="num">Exact</th>
                                <th scope="col" className="num">Picks</th>
                            </tr>
                        </thead>
                        <tbody>
                            {ranked.map((entry, idx) => {
                                const isMe = currentUserId !== null && entry.userId === currentUserId;
                                const displayRank = entry.rank ?? idx + 1;
                                return (
                                    <tr key={entry.userId ?? idx} className={isMe ? "lb-row-me" : ""}>
                                        <td className="lb-rank">{displayRank}</td>
                                        <td className="lb-name">
                                            {entry.displayName}
                                            {isMe && <span className="you-tag">You</span>}
                                        </td>
                                        <td className="num lb-pts">{entry.totalPoints}</td>
                                        <td className="num">{entry.exactCount}</td>
                                        <td className="num">{entry.predictionsCount}</td>
                                    </tr>
                                );
                            })}
                        </tbody>
                    </table>
                </div>
            )}
        </section>
    );
}
