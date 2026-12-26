import { Wifi, WifiOff, RefreshCw } from "lucide-react";
import { CONNECTION_STATUS } from "../utils/matchState";

const STATUS_META = {
    [CONNECTION_STATUS.LIVE]: {
        label: "LIVE",
        className: "conn-live",
        Icon: Wifi
    },
    [CONNECTION_STATUS.CONNECTING]: {
        label: "CONNECTING",
        className: "conn-reconnecting",
        Icon: RefreshCw
    },
    [CONNECTION_STATUS.RECONNECTING]: {
        label: "RECONNECTING",
        className: "conn-reconnecting",
        Icon: RefreshCw
    },
    [CONNECTION_STATUS.OFFLINE]: {
        label: "OFFLINE",
        className: "conn-offline",
        Icon: WifiOff
    }
};

export default function ConnectionBadge({ status }) {
    const meta = STATUS_META[status] || STATUS_META[CONNECTION_STATUS.OFFLINE];
    const { Icon, label, className } = meta;

    return (
        <span
            className={`conn-badge ${className}`}
            role="status"
            aria-live="polite"
            aria-label={`Feed connection status: ${label}`}
        >
            <span className="conn-dot" aria-hidden="true" />
            <Icon size={13} aria-hidden="true" className={className === "conn-reconnecting" ? "spin" : ""} />
            <span>{label}</span>
        </span>
    );
}
