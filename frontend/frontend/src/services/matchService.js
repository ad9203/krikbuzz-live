
import api from "./api";

export const getAllMatches = async () => {
    const response = await api.get("/matches");

    return response.data;
};
