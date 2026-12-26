package krikbuzz_backend.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.util.regex.Pattern;

/**
 * Validates practical email syntax without restricting providers.
 * Rejects malformed inputs like "user@gmail" or "user@company".
 * Does not attempt to verify mailbox existence.
 */
public class EmailFormatValidator implements ConstraintValidator<ValidEmail, String> {

    private static final int MAX_EMAIL_LENGTH = 255;
    private static final int MAX_LOCAL_LENGTH = 64;
    private static final int MAX_DOMAIN_LENGTH = 253;

    private static final Pattern LOCAL_PART_PATTERN =
            Pattern.compile("^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*$");
    private static final Pattern DOMAIN_LABEL_PATTERN =
            Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$");
    private static final Pattern TLD_PATTERN =
            Pattern.compile("^[A-Za-z]{2,63}$");

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null || value.isBlank()) {
            // Leave blank/null enforcement to @NotBlank
            return true;
        }
        return isValidSyntax(value);
    }

    public static boolean isValidSyntax(String raw) {
        if (raw == null) {
            return false;
        }
        String email = raw.trim();
        if (email.isEmpty() || email.length() > MAX_EMAIL_LENGTH) {
            return false;
        }
        for (int i = 0; i < email.length(); i++) {
            if (Character.isWhitespace(email.charAt(i))) {
                return false;
            }
        }

        int atIdx = email.indexOf('@');
        if (atIdx <= 0 || atIdx != email.lastIndexOf('@') || atIdx == email.length() - 1) {
            return false;
        }

        String local = email.substring(0, atIdx);
        String domain = email.substring(atIdx + 1);

        if (local.length() > MAX_LOCAL_LENGTH || domain.length() > MAX_DOMAIN_LENGTH) {
            return false;
        }
        if (!LOCAL_PART_PATTERN.matcher(local).matches()) {
            return false;
        }

        String[] labels = domain.split("\\.", -1);
        if (labels.length < 2) {
            // Requires at least one dot (rejects user@gmail, user@company)
            return false;
        }
        for (String label : labels) {
            if (!DOMAIN_LABEL_PATTERN.matcher(label).matches()) {
                return false;
            }
        }
        return TLD_PATTERN.matcher(labels[labels.length - 1]).matches();
    }
}
