import { WS_BASE_URL } from "./api";
import { CONNECTION_STATUS, computeReconnectDelayMs } from "../utils/matchState";

/**
 * Single-socket WebSocket manager with reconnect-safe replay and cleanup.
 * Always reconnects with the latest processed sequence from getLastSeq().
 */
export function createMatchSocket({
    matchId,
    getLastSeq,
    onEvent,
    onStatusChange
}) {
    let socket = null;
    let reconnectTimer = null;
    let attempt = 0;
    let disposed = false;
    let hasConnectedOnce = false;

    const emitStatus = (status) => {
        if (!disposed && onStatusChange) {
            onStatusChange(status);
        }
    };

    const clearReconnectTimer = () => {
        if (reconnectTimer !== null) {
            window.clearTimeout(reconnectTimer);
            reconnectTimer = null;
        }
    };

    const cleanupSocket = (target) => {
        if (!target) return;
        target.onopen = null;
        target.onmessage = null;
        target.onerror = null;
        target.onclose = null;
        if (target.readyState === WebSocket.OPEN || target.readyState === WebSocket.CONNECTING) {
            target.close(1000, "client cleanup");
        }
    };

    const scheduleReconnect = () => {
        if (disposed || reconnectTimer !== null) return;
        if (typeof navigator !== "undefined" && navigator.onLine === false) {
            emitStatus(CONNECTION_STATUS.OFFLINE);
            return;
        }
        const delay = computeReconnectDelayMs(attempt);
        attempt += 1;
        emitStatus(hasConnectedOnce ? CONNECTION_STATUS.RECONNECTING : CONNECTION_STATUS.OFFLINE);
        reconnectTimer = window.setTimeout(() => {
            reconnectTimer = null;
            connect();
        }, delay);
    };

    const connect = () => {
        if (disposed) return;
        if (socket && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) {
            return;
        }

        const since = Math.max(0, Number(getLastSeq?.()) || 0);
        const url = `${WS_BASE_URL}?matchId=${encodeURIComponent(matchId)}&since=${encodeURIComponent(since)}`;

        emitStatus(hasConnectedOnce ? CONNECTION_STATUS.RECONNECTING : CONNECTION_STATUS.CONNECTING);

        let ws;
        try {
            ws = new WebSocket(url);
        } catch {
            scheduleReconnect();
            return;
        }
        socket = ws;

        ws.onopen = () => {
            if (disposed || socket !== ws) {
                cleanupSocket(ws);
                return;
            }
            hasConnectedOnce = true;
            attempt = 0;
            emitStatus(CONNECTION_STATUS.LIVE);
        };

        ws.onmessage = (messageEvent) => {
            if (disposed || socket !== ws) return;
            try {
                const payload = JSON.parse(messageEvent.data);
                onEvent?.(payload);
            } catch {
                // Ignore malformed non-JSON frames safely
            }
        };

        ws.onerror = () => {
            // onclose handles state transition and reconnect scheduling
        };

        ws.onclose = () => {
            if (socket === ws) {
                socket = null;
            }
            if (!disposed) {
                scheduleReconnect();
            }
        };
    };

    const handleOnline = () => {
        if (disposed) return;
        attempt = 0;
        clearReconnectTimer();
        connect();
    };

    const handleOffline = () => {
        if (disposed) return;
        clearReconnectTimer();
        if (socket) {
            const old = socket;
            socket = null;
            cleanupSocket(old);
        }
        emitStatus(CONNECTION_STATUS.OFFLINE);
    };

    window.addEventListener("online", handleOnline);
    window.addEventListener("offline", handleOffline);
    connect();

    return {
        reconnectNow() {
            if (disposed) return;
            attempt = 0;
            clearReconnectTimer();
            if (socket) {
                const old = socket;
                socket = null;
                cleanupSocket(old);
            }
            connect();
        },
        dispose() {
            disposed = true;
            clearReconnectTimer();
            window.removeEventListener("online", handleOnline);
            window.removeEventListener("offline", handleOffline);
            if (socket) {
                const old = socket;
                socket = null;
                cleanupSocket(old);
            }
        }
    };
}
