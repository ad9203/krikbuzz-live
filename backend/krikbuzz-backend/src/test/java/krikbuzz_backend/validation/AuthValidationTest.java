package krikbuzz_backend.validation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AuthValidationTest {

    @Test
    void acceptsValidEmailsAcrossProvidersAndCustomDomains() {
        List<String> valid = List.of(
                "fan@gmail.com",
                "player.one@outlook.com",
                "cricket+alerts@yahoo.co.in",
                "privacy@proton.me",
                "student@iitb.ac.in",
                "analyst@my-company.io",
                "first_last@sub.domain.org"
        );
        for (String email : valid) {
            assertTrue(EmailFormatValidator.isValidSyntax(email), "Should accept: " + email);
        }
    }

    @Test
    void rejectsMalformedEmails() {
        List<String> invalid = List.of(
                "",
                "   ",
                "user@gmail",
                "user@company",
                "user@",
                "@example.com",
                "user@.com",
                "user@example.",
                "user..name@example.com",
                ".user@example.com",
                "user name@example.com",
                "user@@example.com",
                "user@example.1"
        );
        for (String email : invalid) {
            assertFalse(EmailFormatValidator.isValidSyntax(email), "Should reject: " + email);
        }
    }

    @Test
    void validatesAllPasswordRulesIncludingBcryptUtf8Limit() {
        assertTrue(StrongPasswordValidator.evaluateViolations("StrongPass1!").isEmpty());
        assertTrue(StrongPasswordValidator.evaluateViolations("aB3$cD5_").isEmpty());

        assertFalse(StrongPasswordValidator.evaluateViolations("Ab1!xyz").isEmpty(), "too short (<8)");
        assertFalse(StrongPasswordValidator.evaluateViolations("ALLUPPER1!").isEmpty(), "missing lowercase");
        assertFalse(StrongPasswordValidator.evaluateViolations("alllower1!").isEmpty(), "missing uppercase");
        assertFalse(StrongPasswordValidator.evaluateViolations("NoDigits!!").isEmpty(), "missing digit");
        assertFalse(StrongPasswordValidator.evaluateViolations("NoSpecial12").isEmpty(), "missing special");
        assertFalse(StrongPasswordValidator.evaluateViolations("SpaceOnly1 ").isEmpty(), "whitespace is not special");

        // 72 ASCII chars ok; 73 ASCII chars rejected
        String exact72 = "Aa1!" + "x".repeat(68);
        String over72 = "Aa1!" + "x".repeat(69);
        assertTrue(StrongPasswordValidator.evaluateViolations(exact72).isEmpty());
        assertFalse(StrongPasswordValidator.evaluateViolations(over72).isEmpty());

        // Multi-byte UTF-8: 30 chars that exceed 72 UTF-8 bytes must be rejected
        String multiByteOver72 = "Aa1!" + "é".repeat(35); // 4 + 70 = 74 UTF-8 bytes
        assertTrue(multiByteOver72.length() < 72);
        assertFalse(StrongPasswordValidator.evaluateViolations(multiByteOver72).isEmpty());
    }
}
