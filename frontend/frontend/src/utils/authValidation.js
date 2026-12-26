export const PASSWORD_MIN_LENGTH = 8;
export const PASSWORD_MAX_UTF8_BYTES = 72;

const MAX_EMAIL_LENGTH = 255;
const MAX_LOCAL_LENGTH = 64;
const MAX_DOMAIN_LENGTH = 253;

const LOCAL_PART_REGEX = /^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*$/;
const DOMAIN_LABEL_REGEX = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$/;
const TLD_REGEX = /^[A-Za-z]{2,63}$/;

export function getUtf8ByteLength(text) {
    if (!text) return 0;
    return new TextEncoder().encode(text).length;
}

export function isValidEmailSyntax(raw) {
    if (typeof raw !== "string") return false;
    const email = raw.trim();
    if (!email || email.length > MAX_EMAIL_LENGTH) return false;
    if (/\s/.test(email)) return false;

    const atIdx = email.indexOf("@");
    if (atIdx <= 0 || atIdx !== email.lastIndexOf("@") || atIdx === email.length - 1) {
        return false;
    }

    const local = email.slice(0, atIdx);
    const domain = email.slice(atIdx + 1);
    if (local.length > MAX_LOCAL_LENGTH || domain.length > MAX_DOMAIN_LENGTH) {
        return false;
    }
    if (!LOCAL_PART_REGEX.test(local)) return false;

    const labels = domain.split(".");
    if (labels.length < 2) return false;
    for (const label of labels) {
        if (!DOMAIN_LABEL_REGEX.test(label)) return false;
    }
    return TLD_REGEX.test(labels[labels.length - 1]);
}

export function getEmailValidationError(raw) {
    if (!raw || !raw.trim()) {
        return "Email is required.";
    }
    if (!isValidEmailSyntax(raw)) {
        return "Enter a valid email address (e.g. name@example.com).";
    }
    return null;
}

export function evaluatePasswordRules(password) {
    const value = typeof password === "string" ? password : "";
    const byteLength = getUtf8ByteLength(value);

    return [
        {
            id: "length",
            label: `At least ${PASSWORD_MIN_LENGTH} characters`,
            met: value.length >= PASSWORD_MIN_LENGTH
        },
        {
            id: "maxBytes",
            label: `At most ${PASSWORD_MAX_UTF8_BYTES} bytes (BCrypt limit)`,
            met: byteLength <= PASSWORD_MAX_UTF8_BYTES
        },
        {
            id: "lower",
            label: "One lowercase letter (a–z)",
            met: /[a-z]/.test(value)
        },
        {
            id: "upper",
            label: "One uppercase letter (A–Z)",
            met: /[A-Z]/.test(value)
        },
        {
            id: "digit",
            label: "One digit (0–9)",
            met: /[0-9]/.test(value)
        },
        {
            id: "special",
            label: "One special character (e.g. !@#$%)",
            met: /[^\w\s]|_/.test(value)
        }
    ];
}

export function isPasswordStrong(password) {
    return evaluatePasswordRules(password).every((rule) => rule.met);
}

export function getPasswordValidationError(password) {
    const unmet = evaluatePasswordRules(password).filter((rule) => !rule.met);
    if (unmet.length === 0) return null;
    return `Password must meet all requirements: ${unmet.map((r) => r.label.toLowerCase()).join(", ")}.`;
}
