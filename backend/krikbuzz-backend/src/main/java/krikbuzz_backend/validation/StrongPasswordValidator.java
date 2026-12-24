package krikbuzz_backend.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Enforces signup password complexity and BCrypt's 72-byte UTF-8 safety limit.
 */
public class StrongPasswordValidator implements ConstraintValidator<ValidPassword, String> {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_UTF8_BYTES = 72;

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null || value.isEmpty()) {
            // Leave blank/null enforcement to @NotBlank
            return true;
        }
        List<String> errors = evaluateViolations(value);
        if (errors.isEmpty()) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        context.buildConstraintViolationWithTemplate(String.join(", ", errors))
                .addConstraintViolation();
        return false;
    }

    public static List<String> evaluateViolations(String password) {
        List<String> violations = new ArrayList<>();
        if (password == null || password.length() < MIN_LENGTH) {
            violations.add("must be at least " + MIN_LENGTH + " characters");
        }
        if (password != null && password.getBytes(StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
            violations.add("must not exceed " + MAX_UTF8_BYTES + " bytes (BCrypt limit)");
        }

        boolean hasLower = false;
        boolean hasUpper = false;
        boolean hasDigit = false;
        boolean hasSpecial = false;

        if (password != null) {
            for (int i = 0; i < password.length(); i++) {
                char c = password.charAt(i);
                if (c >= 'a' && c <= 'z') {
                    hasLower = true;
                } else if (c >= 'A' && c <= 'Z') {
                    hasUpper = true;
                } else if (c >= '0' && c <= '9') {
                    hasDigit = true;
                } else if (!Character.isWhitespace(c)) {
                    hasSpecial = true;
                }
            }
        }

        if (!hasLower) {
            violations.add("must include a lowercase letter");
        }
        if (!hasUpper) {
            violations.add("must include an uppercase letter");
        }
        if (!hasDigit) {
            violations.add("must include a digit");
        }
        if (!hasSpecial) {
            violations.add("must include a special character");
        }
        return violations;
    }
}
