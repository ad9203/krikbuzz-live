import { useEffect, useRef, useState } from "react";
import { MessageSquare, Send } from "lucide-react";
import { sendChatMessage } from "../services/chatService";
import {
    MAX_CHAT_LENGTH,
    isTimeoutError,
    mapChatErrorMessage,
    validateChatText
} from "../utils/chatState";

function formatChatTime(createdAt) {
    if (!createdAt) return "";
    const parsed = new Date(createdAt);
    if (Number.isNaN(parsed.getTime())) return "";
    return parsed.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
}

export default function FanChatPanel({
    matchId,
    messages,
    loading,
    loadError,
    user,
    onMessageSent
}) {
    const [text, setText] = useState("");
    const [sending, setSending] = useState(false);
    const [feedback, setFeedback] = useState(null);
    const endRef = useRef(null);

    const isFan = user?.role === "FAN";

    useEffect(() => {
        if (messages.length > 0 && endRef.current?.scrollIntoView) {
            endRef.current.scrollIntoView({ behavior: "smooth", block: "nearest" });
        }
    }, [messages.length]);

    const handleSubmit = async (e) => {
        e.preventDefault();
        if (sending || !isFan) return;

        const validationError = validateChatText(text);
        if (validationError) {
            setFeedback({ type: "error", text: validationError });
            return;
        }

        setSending(true);
        setFeedback(null);
        try {
            const saved = await sendChatMessage(matchId, text.trim());
            setText("");
            onMessageSent?.(saved);
        } catch (err) {
            const status = err?.response?.status;
            setFeedback({
                type: isTimeoutError(err) || status === 429 || status === 503 ? "warn" : "error",
                text: mapChatErrorMessage(err)
            });
        } finally {
            setSending(false);
        }
    };

    return (
        <section className="panel chat-panel" aria-label="Live fan chat">
            <div className="panel-header">
                <h3 className="panel-title-icon">
                    <MessageSquare size={16} aria-hidden="true" />
                    <span>Fan Chat</span>
                </h3>
                <span className="panel-meta">AI moderated • 5 msg / 10s</span>
            </div>

            <div className="chat-list-wrap" role="log" aria-live="polite" aria-relevant="additions">
                {loading && <p className="muted-note">Loading chat...</p>}
                {!loading && loadError && (
                    <p className="inline-feedback feedback-error" role="alert">
                        {loadError}
                    </p>
                )}
                {!loading && !loadError && messages.length === 0 && (
                    <p className="muted-note">No messages yet. Start the banter!</p>
                )}
                {!loading && !loadError && messages.length > 0 && (
                    <ul className="chat-list">
                        {messages.map((msg) => (
                            <li key={msg.id} className="chat-item">
                                <div className="chat-item-meta">
                                    <span className="chat-sender">{msg.displayName}</span>
                                    <span className="chat-time">{formatChatTime(msg.createdAt)}</span>
                                </div>
                                <p className="chat-text">{msg.text}</p>
                            </li>
                        ))}
                        <li ref={endRef} aria-hidden="true" />
                    </ul>
                )}
            </div>

            {!user && (
                <p className="muted-note chat-note">
                    Sign in as a FAN in the Predictions section above to join the conversation.
                </p>
            )}
            {user && !isFan && (
                <p className="inline-feedback feedback-warn">
                    Fan chat posting is restricted to FAN accounts.
                </p>
            )}

            {isFan && (
                <form className="chat-form" onSubmit={handleSubmit}>
                    <div className="chat-input-row">
                        <input
                            type="text"
                            placeholder="Say something about the match..."
                            aria-label="Chat message"
                            maxLength={MAX_CHAT_LENGTH}
                            value={text}
                            onChange={(e) => {
                                setText(e.target.value);
                                setFeedback(null);
                            }}
                            disabled={sending}
                        />
                        <button type="submit" className="btn-primary chat-send-btn" disabled={sending || !text.trim()}>
                            <Send size={15} aria-hidden="true" />
                            <span>{sending ? "Sending" : "Send"}</span>
                        </button>
                    </div>
                    <div className="chat-meta-row">
                        <span>{text.length}/{MAX_CHAT_LENGTH}</span>
                        <span>Moderated before broadcast</span>
                    </div>
                </form>
            )}

            {feedback && (
                <p
                    className={`inline-feedback ${feedback.type === "warn" ? "feedback-warn" : "feedback-error"}`}
                    role="alert"
                >
                    {feedback.text}
                </p>
            )}
        </section>
    );
}
