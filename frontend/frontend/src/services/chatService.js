import api from "./api";

export const getChatHistory = async (matchId, signal) => {
    const response = await api.get(`/matches/${encodeURIComponent(matchId)}/chat`, {
        signal
    });
    return response.data;
};

export const sendChatMessage = async (matchId, text) => {
    const response = await api.post(`/matches/${encodeURIComponent(matchId)}/chat`, {
        text
    });
    return response.data;
};
