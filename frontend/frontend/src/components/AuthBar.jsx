import { useState } from "react";
import { LogOut, UserCheck } from "lucide-react";
import { login, signup } from "../services/authService";

export default function AuthBar({ user, onAuthenticated, onLogout }) {
    const [mode, setMode] = useState("login");
    const [name, setName] = useState("");
    const [email, setEmail] = useState("");
    const [password, setPassword] = useState("");
    const [submitting, setSubmitting] = useState(false);
    const [error, setError] = useState("");

    if (user) {
        return (
            <div className="auth-signed-in">
                <div className="auth-user-meta">
                    <UserCheck size={15} aria-hidden="true" />
                    <span>
                        Signed in as <strong>{user.name}</strong>
                    </span>
                    <span className={`role-pill role-${String(user.role).toLowerCase()}`}>
                        {user.role}
                    </span>
                </div>
                <button type="button" className="btn-subtle" onClick={onLogout}>
                    <LogOut size={14} aria-hidden="true" />
                    <span>Sign out</span>
                </button>
            </div>
        );
    }

    const handleSubmit = async (e) => {
        e.preventDefault();
        if (submitting) return;
        setSubmitting(true);
        setError("");
        try {
            const data = mode === "signup"
                ? await signup({ name, email, password })
                : await login({ email, password });
            setName("");
            setPassword("");
            onAuthenticated(data.user);
        } catch (err) {
            setError(err?.response?.data?.message || "Authentication failed. Please check your details.");
        } finally {
            setSubmitting(false);
        }
    };

    return (
        <div className="auth-box">
            <div className="auth-tabs" role="tablist" aria-label="Account access">
                <button
                    type="button"
                    role="tab"
                    aria-selected={mode === "login"}
                    className={`auth-tab ${mode === "login" ? "auth-tab-active" : ""}`}
                    onClick={() => {
                        setMode("login");
                        setError("");
                    }}
                >
                    Sign in
                </button>
                <button
                    type="button"
                    role="tab"
                    aria-selected={mode === "signup"}
                    className={`auth-tab ${mode === "signup" ? "auth-tab-active" : ""}`}
                    onClick={() => {
                        setMode("signup");
                        setError("");
                    }}
                >
                    Create fan account
                </button>
            </div>

            <form className="auth-form" onSubmit={handleSubmit}>
                {mode === "signup" && (
                    <input
                        type="text"
                        placeholder="Display name"
                        aria-label="Display name"
                        value={name}
                        onChange={(e) => setName(e.target.value)}
                        required
                        autoComplete="name"
                    />
                )}
                <input
                    type="email"
                    placeholder="Email address"
                    aria-label="Email address"
                    value={email}
                    onChange={(e) => setEmail(e.target.value)}
                    required
                    autoComplete="email"
                />
                <input
                    type="password"
                    placeholder={mode === "signup" ? "Password (min 8 chars)" : "Password"}
                    aria-label="Password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    required
                    minLength={mode === "signup" ? 8 : 1}
                    autoComplete={mode === "signup" ? "new-password" : "current-password"}
                />
                <button type="submit" className="btn-primary auth-submit" disabled={submitting}>
                    {submitting ? "Please wait..." : mode === "signup" ? "Sign up & play" : "Sign in"}
                </button>
            </form>

            {error && (
                <p className="inline-feedback feedback-error" role="alert">
                    {error}
                </p>
            )}
        </div>
    );
}
