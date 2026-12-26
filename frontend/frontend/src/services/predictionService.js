import api from "./api";

export const submitPrediction = async (matchId, { innings, over, bucket }) => {
    const response = await api.post(`/matches/${encodeURIComponent(matchId)}/predictions`, {
        innings,
        over,
        bucket
    });
    return response.data;
};

export const getMyPredictions = async (matchId, signal) => {
    const response = await api.get(`/matches/${encodeURIComponent(matchId)}/predictions/me`, {
        signal
    });
    return response.data;
};

export const getLeaderboard = async (matchId, signal) => {
    const response = await api.get(`/matches/${encodeURIComponent(matchId)}/leaderboard`, {
        signal
    });
    return response.data;
};
