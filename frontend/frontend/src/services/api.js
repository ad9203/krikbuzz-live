import axios from "axios";

const DEFAULT_API_BASE_URL = "http://localhost:8080/api";

export const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || DEFAULT_API_BASE_URL).replace(/\/+$/, "");

function deriveWsBaseUrl(apiBaseUrl) {
    try {
        const parsed = new URL(apiBaseUrl);
        parsed.protocol = parsed.protocol === "https:" ? "wss:" : "ws:";
        parsed.pathname = parsed.pathname.replace(/\/api\/?$/, "") + "/ws";
        parsed.search = "";
        parsed.hash = "";
        return parsed.toString().replace(/\/+$/, "");
    } catch {
        return "ws://localhost:8080/ws";
    }
}

export const WS_BASE_URL = (import.meta.env.VITE_WS_BASE_URL || deriveWsBaseUrl(API_BASE_URL)).replace(/\/+$/, "");

const api = axios.create({
    baseURL: API_BASE_URL,
    timeout: 10000,
    headers: {
        "Content-Type": "application/json"
    }
});

export default api;
