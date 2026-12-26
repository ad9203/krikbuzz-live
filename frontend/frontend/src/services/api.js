import axios from "axios";

const DEFAULT_API_BASE_URL = "http://localhost:8080/api";
const TOKEN_STORAGE_KEY = "krikbuzz_auth_token";

export const API_BASE_URL = (import.meta.env?.VITE_API_BASE_URL || DEFAULT_API_BASE_URL).replace(/\/+$/, "");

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

export const WS_BASE_URL = (import.meta.env?.VITE_WS_BASE_URL || deriveWsBaseUrl(API_BASE_URL)).replace(/\/+$/, "");

let inMemoryToken = null;

export function getAuthToken() {
    if (inMemoryToken) return inMemoryToken;
    try {
        inMemoryToken = window.localStorage.getItem(TOKEN_STORAGE_KEY);
        return inMemoryToken;
    } catch {
        return null;
    }
}

export function setAuthToken(token) {
    inMemoryToken = token || null;
    try {
        if (token) {
            window.localStorage.setItem(TOKEN_STORAGE_KEY, token);
        } else {
            window.localStorage.removeItem(TOKEN_STORAGE_KEY);
        }
    } catch {
        // Ignore storage errors (private browsing, etc.)
    }
}

export function clearAuthToken() {
    setAuthToken(null);
}

const api = axios.create({
    baseURL: API_BASE_URL,
    timeout: 10000,
    headers: {
        "Content-Type": "application/json"
    }
});

api.interceptors.request.use((config) => {
    const token = getAuthToken();
    if (token) {
        config.headers = config.headers || {};
        config.headers.Authorization = `Bearer ${token}`;
    }
    return config;
});

export default api;
