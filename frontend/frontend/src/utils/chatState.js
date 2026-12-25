export const MAX_CHAT_LENGTH = 500;
export const MAX_CHAT_HISTORY = 50;

export function validateChatText(raw) {
    if (typeof raw !== "string" || !raw.trim()) {
        return "Please enter a message.";
    }
    if (raw.trim().length > MAX_CHAT_LENGTH) {
        return `Message must not exceed ${MAX_CHAT_LENGTH} characters.`;
    }
    return null;
}

/**
 * Merges a new chat message into the list, deduplicating by message id
 * and capping to the latest 50 messages in chronological order.
 */
export function mergeChatMessage(messages, incoming, activeMatchId, activeCycle = null) {
    if (!incoming || incoming.matchId !== activeMatchId) {
        return messages;
    }
    if (
        Number.isInteger(activeCycle) && activeCycle > 0 &&
        Number.isInteger(incoming.cycle) && incoming.cycle !== activeCycle
    ) {
        return messages;
    }
    if (incoming.id !== undefined && incoming.id !== null) {
        if (messages.some((m) => m.id === incoming.id)) {
            return messages;
        }
    }
    const next = [...messages, {
        id: incoming.id,
        matchId: incoming.matchId,
        cycle: incoming.cycle ?? (Number.isInteger(activeCycle) ? activeCycle : 1),
        displayName: incoming.displayName,
        text: incoming.text,
        createdAt: incoming.createdAt
    }];
    if (next.length > MAX_CHAT_HISTORY) {
        return next.slice(next.length - MAX_CHAT_HISTORY);
    }
    return next;
}

export function normalizeChatHistory(history, activeCycle = null) {
    if (!Array.isArray(history)) return [];
    const byId = new Map();
    for (const msg of history) {
        if (msg && msg.id !== undefined && msg.id !== null) {
            if (
                Number.isInteger(activeCycle) && activeCycle > 0 &&
                Number.isInteger(msg.cycle) && msg.cycle !== activeCycle
            ) {
                continue;
            }
            byId.set(msg.id, {
                id: msg.id,
                matchId: msg.matchId,
                cycle: msg.cycle ?? (Number.isInteger(activeCycle) ? activeCycle : 1),
                displayName: msg.displayName,
                text: msg.text,
                createdAt: msg.createdAt
            });
        }
    }
    const items = Array.from(byId.values());
    if (items.length > MAX_CHAT_HISTORY) {
        return items.slice(items.length - MAX_CHAT_HISTORY);
    }
    return items;
}

export function isTimeoutError(err) {
    return err?.code === "ECONNABORTED" || err?.code === "ETIMEDOUT";
}

export function buildChatLoadKey(matchId, reloadTick, cycle = null) {
    if (!matchId) return "";
    return Number.isInteger(cycle) && cycle > 0
        ? `${matchId}:${reloadTick}:c${cycle}`
        : `${matchId}:${reloadTick}`;
}

export function isChatHistoryLoading({ loading, error, selectedMatchId, reloadTick, chatLoadedKey, activeCycle = null }) {
    const activeKey = buildChatLoadKey(selectedMatchId, reloadTick, activeCycle);
    return Boolean(!loading && !error && activeKey && chatLoadedKey !== activeKey);
}

export function shouldApplyChatLoadResult({ requestKey, activeKey, aborted }) {
    return Boolean(!aborted && requestKey && requestKey === activeKey);
}

export function mapChatErrorMessage(err) {
    if (isTimeoutError(err)) {
        return "Moderation timed out while checking your message. It was not posted — please try again.";
    }
    const status = err?.response?.status;
    const serverMessage = err?.response?.data?.message;

    if (status === 422) {
        return serverMessage || "Your message was blocked by moderation for violating community guidelines.";
    }
    if (status === 429) {
        return serverMessage || "Slow down! You can send up to 5 messages every 10 seconds.";
    }
    if (status === 503) {
        return serverMessage || "Chat moderation is temporarily unavailable. Your message was not posted — please try again shortly.";
    }
    if (status === 401) {
        return "Please sign in as a FAN to send chat messages.";
    }
    if (status === 403) {
        return "Only FAN accounts can post in fan chat.";
    }
    if (status === 400) {
        return serverMessage || "Please enter a valid message (1–500 characters).";
    }
    return "Unable to send message right now. Please try again.";
}
