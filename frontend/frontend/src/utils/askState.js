export const MAX_ASK_LENGTH = 300;
export const MAX_ASK_HISTORY = 20;

export const QUICK_QUESTIONS = [
    "What is the current score?",
    "How many runs in the last over?",
    "What is the run rate and extras?",
    "Who is the top scorer?"
];

export function validateAskQuestion(raw) {
    if (typeof raw !== "string") {
        return "Please enter a question.";
    }
    const trimmed = raw.trim();
    if (!trimmed) {
        return "Question cannot be empty.";
    }
    if (trimmed.length > MAX_ASK_LENGTH) {
        return `Question must be ${MAX_ASK_LENGTH} characters or fewer.`;
    }
    return null;
}

export function appendAskHistory(history, entry) {
    const safeHistory = Array.isArray(history) ? history : [];
    if (!entry || !entry.question || !entry.answer) {
        return safeHistory;
    }
    const next = [...safeHistory, entry];
    return next.length > MAX_ASK_HISTORY ? next.slice(next.length - MAX_ASK_HISTORY) : next;
}

export function isAskTimeoutError(error) {
    return error?.code === "ECONNABORTED" || error?.code === "ETIMEDOUT";
}

export function mapAskErrorMessage(error) {
    if (isAskTimeoutError(error)) {
        return "The request timed out while waiting for an AI answer. Please try again.";
    }
    const status = error?.response?.status;
    if (status === 400) {
        return error?.response?.data?.message || "Please enter a valid question (max 300 characters).";
    }
    if (status === 401) {
        return "Please sign in as a FAN to ask the match.";
    }
    if (status === 403) {
        return "Only FAN accounts can ask match questions.";
    }
    if (status === 404) {
        return "This match could not be found.";
    }
    if (status === 429) {
        return "Rate limit reached (max 5 questions per minute). Please wait a moment.";
    }
    if (status === 503) {
        return "Ask the Match AI service is currently unavailable. Please try again shortly.";
    }
    return "Unable to reach Ask the Match right now. Please try again.";
}
