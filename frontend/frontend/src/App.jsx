
import { useEffect, useState } from "react";
import { getAllMatches } from "./services/matchService";
import "./App.css";

function App() {

    const [matches, setMatches] = useState([]);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState("");

    useEffect(() => {

        const fetchMatches = async () => {
            try {
                const data = await getAllMatches();
                setMatches(data);
            } catch (err) {
                console.error("Error fetching matches:", err);
                setError("Unable to load matches. Please try again.");
            } finally {
                setLoading(false);
            }
        };

        fetchMatches();

    }, []);

    if (loading) {
        return <h2 className="message">Loading matches...</h2>;
    }

    if (error) {
        return <h2 className="message error">{error}</h2>;
    }

    return (
        <div className="app-container">

            <header className="app-header">
                <h1>Krikbuzz Live</h1>
                <p>Live Cricket Match Centre</p>
            </header>

            <main className="matches-container">

                <h2>Matches</h2>

                {matches.length === 0 ? (
                    <p>No matches available.</p>
                ) : (

                    <div className="match-list">

                        {matches.map((match) => (

                            <div className="match-card" key={match.id}>

                                <div className="match-status">
                                    <span className="live-dot"></span>
                                    {match.status}
                                </div>

                                <div className="teams">

                                    <h3>{match.teamA}</h3>

                                    <h3>{match.teamB}</h3>

                                </div>

                                <div className="score">

                                    <p>
                                        {match.totalRuns}/{match.wickets}
                                    </p>

                                    <span>
                                        Innings {match.currentInnings}
                                    </span>

                                </div>

                                <p className="overs">
                                    Overs: {match.overs ?? `${Math.floor(match.legalBalls / 6)}.${match.legalBalls % 6}`}
                                    {typeof match.runRate === "number" ? ` • RR: ${match.runRate.toFixed(2)}` : ""}
                                </p>

                            </div>

                        ))}

                    </div>

                )}

            </main>

        </div>
    );
}

export default App;
