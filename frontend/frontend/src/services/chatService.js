import api from "./api.js";

export const CHAT_REQUEST_TIMEOUT_MS = 20000;

export const getChatHistory = async (matchId, signal) => {
    const response = await api.get(`/matches/${encodeURIComponent(matchId)}/chat`, {
        signal
    });
    return response.data;
};

export const sendChatMessage = async (matchId, text) => {
    const response = await api.post(
        `/matches/${encodeURIComponent(matchId)}/chat`,
        { text },
        { timeout: CHAT_REQUEST_TIMEOUT_MS }
    );
    return response.data;
};
