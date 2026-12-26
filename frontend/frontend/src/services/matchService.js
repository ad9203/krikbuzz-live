import api from "./api";

export const getAllMatches = async (signal) => {
    const response = await api.get("/matches", { signal });
    return response.data;
};

export const getBallsSince = async (matchId, since = 0, signal) => {
    const response = await api.get(`/matches/${encodeURIComponent(matchId)}/balls`, {
        params: { since },
        signal
    });
    return response.data;
};

export const getMatchResults = async (matchId, limit = 10, signal) => {
    const response = await api.get(`/matches/${encodeURIComponent(matchId)}/results`, {
        params: { limit },
        signal
    });
    return response.data;
};
