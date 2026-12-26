import { useRef, useState } from "react";
import { Sparkles, Send } from "lucide-react";
import { askMatchQuestion } from "../services/askService";
import {
    MAX_ASK_LENGTH,
    QUICK_QUESTIONS,
    appendAskHistory,
    isAskTimeoutError,
    mapAskErrorMessage,
    validateAskQuestion
} from "../utils/askState";

export default function AskMatchPanel({ matchId, user }) {
    const [question, setQuestion] = useState("");
    const [asking, setAsking] = useState(false);
    const [feedback, setFeedback] = useState(null);
    const [historyByMatch, setHistoryByMatch] = useState({});
    const nextIdRef = useRef(1);

    const isFan = user?.role === "FAN";
    const history = (matchId && historyByMatch[matchId]) || [];

    const submitQuestion = async (rawText) => {
        if (asking || !isFan || !matchId) return;

        const validationError = validateAskQuestion(rawText);
        if (validationError) {
            setFeedback({ type: "error", text: validationError });
            return;
        }

        const trimmed = rawText.trim();
        setAsking(true);
        setFeedback(null);
        try {
            const response = await askMatchQuestion(matchId, trimmed);
            const answer = typeof response?.answer === "string" ? response.answer.trim() : "";
            if (!answer) {
                setFeedback({ type: "warn", text: "No answer was returned. Please try again." });
                return;
            }
            const entry = {
                id: nextIdRef.current++,
                question: trimmed,
                answer
            };
            setHistoryByMatch((prev) => ({
                ...prev,
                [matchId]: appendAskHistory(prev[matchId], entry)
            }));
            setQuestion("");
        } catch (err) {
            const status = err?.response?.status;
            setFeedback({
                type: isAskTimeoutError(err) || status === 429 || status === 503 ? "warn" : "error",
                text: mapAskErrorMessage(err)
            });
        } finally {
            setAsking(false);
        }
    };

    const handleSubmit = (e) => {
        e.preventDefault();
        submitQuestion(question);
    };

    return (
        <section className="panel ask-panel" aria-label="Ask the Match">
            <div className="panel-header">
                <h3 className="panel-title-icon">
                    <Sparkles size={16} aria-hidden="true" />
                    <span>Ask the Match</span>
                </h3>
                <span className="panel-meta">AI grounded • 5 Q / min</span>
            </div>

            {!user && (
                <p className="muted-note">
                    Sign in as a FAN in the Predictions section above to ask questions about this match.
                </p>
            )}
            {user && !isFan && (
                <p className="inline-feedback feedback-warn">
                    Ask the Match is restricted to FAN accounts.
                </p>
            )}

            {isFan && (
                <>
                    <div className="ask-chips" role="group" aria-label="Quick match questions">
                        {QUICK_QUESTIONS.map((chip) => (
                            <button
                                key={chip}
                                type="button"
                                className="ask-chip"
                                disabled={asking}
                                onClick={() => submitQuestion(chip)}
                            >
                                {chip}
                            </button>
                        ))}
                    </div>

                    <form className="chat-form" onSubmit={handleSubmit}>
                        <div className="chat-input-row">
                            <input
                                type="text"
                                placeholder="Ask about score, overs, extras, or last over..."
                                aria-label="Match question"
                                maxLength={MAX_ASK_LENGTH}
                                value={question}
                                onChange={(e) => {
                                    setQuestion(e.target.value);
                                    setFeedback(null);
                                }}
                                disabled={asking}
                            />
                            <button
                                type="submit"
                                className="btn-primary chat-send-btn"
                                disabled={asking || !question.trim()}
                            >
                                <Send size={15} aria-hidden="true" />
                                <span>{asking ? "Asking..." : "Ask"}</span>
                            </button>
                        </div>
                        <div className="chat-meta-row">
                            <span>{question.length}/{MAX_ASK_LENGTH}</span>
                            <span>Grounded in live persisted match data</span>
                        </div>
                    </form>
                </>
            )}

            {feedback && (
                <p
                    className={`inline-feedback ${feedback.type === "warn" ? "feedback-warn" : "feedback-error"}`}
                    role="alert"
                >
                    {feedback.text}
                </p>
            )}

            {history.length > 0 && (
                <ul className="ask-history" aria-live="polite">
                    {[...history].reverse().map((item) => (
                        <li key={item.id} className="ask-item">
                            <p className="ask-question">{item.question}</p>
                            <p className="ask-answer">{item.answer}</p>
                        </li>
                    ))}
                </ul>
            )}
        </section>
    );
}
