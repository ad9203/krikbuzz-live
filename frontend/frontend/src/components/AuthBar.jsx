import { useMemo, useState } from "react";
import { Check, Circle, LogOut, UserCheck } from "lucide-react";
import { login, signup } from "../services/authService";
import {
    evaluatePasswordRules,
    getEmailValidationError,
    getPasswordValidationError,
    isValidEmailSyntax
} from "../utils/authValidation";

export default function AuthBar({ user, onAuthenticated, onLogout }) {
    const [mode, setMode] = useState("login");
    const [name, setName] = useState("");
    const [email, setEmail] = useState("");
    const [password, setPassword] = useState("");
    const [emailTouched, setEmailTouched] = useState(false);
    const [submitting, setSubmitting] = useState(false);
    const [error, setError] = useState("");

    const passwordRules = useMemo(() => evaluatePasswordRules(password), [password]);
    const showEmailError = mode === "signup" && emailTouched && email.length > 0 && !isValidEmailSyntax(email);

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

    const switchMode = (nextMode) => {
        setMode(nextMode);
        setError("");
        setEmailTouched(false);
    };

    const handleSubmit = async (e) => {
        e.preventDefault();
        if (submitting) return;

        setEmailTouched(true);
        const trimmedEmail = email.trim();

        if (mode === "signup") {
            if (!name.trim()) {
                setError("Display name is required.");
                return;
            }
            const emailError = getEmailValidationError(trimmedEmail);
            if (emailError) {
                setError(emailError);
                return;
            }
            const passwordError = getPasswordValidationError(password);
            if (passwordError) {
                setError(passwordError);
                return;
            }
        } else {
            const emailError = getEmailValidationError(trimmedEmail);
            if (emailError) {
                setError(emailError);
                return;
            }
        }

        setSubmitting(true);
        setError("");
        try {
            const data = mode === "signup"
                ? await signup({ name: name.trim(), email: trimmedEmail, password })
                : await login({ email: trimmedEmail, password });
            setName("");
            setPassword("");
            setEmailTouched(false);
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
                    onClick={() => switchMode("login")}
                >
                    Sign in
                </button>
                <button
                    type="button"
                    role="tab"
                    aria-selected={mode === "signup"}
                    className={`auth-tab ${mode === "signup" ? "auth-tab-active" : ""}`}
                    onClick={() => switchMode("signup")}
                >
                    Create fan account
                </button>
            </div>

            <form className="auth-form" onSubmit={handleSubmit} noValidate>
                {mode === "signup" && (
                    <input
                        type="text"
                        placeholder="Display name"
                        aria-label="Display name"
                        value={name}
                        onChange={(e) => {
                            setName(e.target.value);
                            setError("");
                        }}
                        required
                        autoComplete="name"
                    />
                )}
                <div className="auth-field">
                    <input
                        type="email"
                        placeholder="Email address"
                        aria-label="Email address"
                        aria-invalid={showEmailError}
                        value={email}
                        onChange={(e) => {
                            setEmail(e.target.value);
                            setError("");
                        }}
                        onBlur={() => setEmailTouched(true)}
                        required
                        autoComplete="email"
                    />
                    {showEmailError && (
                        <span className="field-error" role="alert">
                            Enter a valid email address (e.g. name@example.com).
                        </span>
                    )}
                </div>
                <input
                    type="password"
                    placeholder={mode === "signup" ? "Strong password" : "Password"}
                    aria-label="Password"
                    value={password}
                    onChange={(e) => {
                        setPassword(e.target.value);
                        setError("");
                    }}
                    required
                    autoComplete={mode === "signup" ? "new-password" : "current-password"}
                />

                {mode === "signup" && (
                    <ul className="password-checklist" aria-label="Password requirements">
                        {passwordRules.map((rule) => (
                            <li
                                key={rule.id}
                                className={rule.met ? "pw-rule pw-rule-met" : "pw-rule"}
                            >
                                {rule.met
                                    ? <Check size={12} aria-hidden="true" />
                                    : <Circle size={12} aria-hidden="true" />}
                                <span>{rule.label}</span>
                            </li>
                        ))}
                    </ul>
                )}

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
