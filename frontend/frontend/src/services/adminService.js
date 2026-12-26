import api from "./api.js";

export const DEFAULT_SIMULATOR_MATCH_ID = "demo";

export const getSimulatorStatus = async (matchId = DEFAULT_SIMULATOR_MATCH_ID, signal) => {
    const response = await api.post(
        `/matches/${encodeURIComponent(matchId)}/simulate`,
        { action: "status" },
        { signal }
    );
    return response.data;
};

export const controlSimulator = async (matchId = DEFAULT_SIMULATOR_MATCH_ID, action, signal) => {
    const response = await api.post(
        `/matches/${encodeURIComponent(matchId)}/simulate`,
        { action },
        { signal }
    );
    return response.data;
};
