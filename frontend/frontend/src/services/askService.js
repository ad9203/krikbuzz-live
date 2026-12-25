import api from "./api.js";

export const ASK_REQUEST_TIMEOUT_MS = 22000;

export const askMatchQuestion = async (matchId, question) => {
    const response = await api.post(
        `/matches/${encodeURIComponent(matchId)}/ask`,
        { question },
        { timeout: ASK_REQUEST_TIMEOUT_MS }
    );
    return response.data;
};
