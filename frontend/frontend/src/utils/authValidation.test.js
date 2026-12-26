import test from "node:test";
import assert from "node:assert/strict";
import {
    isValidEmailSyntax,
    getEmailValidationError,
    evaluatePasswordRules,
    isPasswordStrong,
    getPasswordValidationError
} from "./authValidation.js";

test("isValidEmailSyntax accepts standard and custom domains and rejects malformed addresses", () => {
    for (const valid of [
        "fan@gmail.com",
        "player.one@outlook.com",
        "cricket+news@yahoo.co.in",
        "user@proton.me",
        "student@college.ac.in",
        "dev@custom-company.io"
    ]) {
        assert.equal(isValidEmailSyntax(valid), true, `Expected valid: ${valid}`);
        assert.equal(getEmailValidationError(valid), null);
    }

    for (const invalid of ["user@gmail", "user@company", "user@example.", "user..a@gmail.com", "a b@gmail.com", ""]) {
        assert.equal(isValidEmailSyntax(invalid), false, `Expected invalid: ${invalid}`);
        assert.ok(getEmailValidationError(invalid));
    }
});

test("evaluatePasswordRules checks length, UTF-8 byte cap, case, digit, and special character", () => {
    assert.equal(isPasswordStrong("StrongPass1!"), true);
    assert.equal(getPasswordValidationError("StrongPass1!"), null);

    assert.equal(isPasswordStrong("Ab1!x"), false);
    assert.equal(isPasswordStrong("alllower1!"), false);
    assert.equal(isPasswordStrong("ALLUPPER1!"), false);
    assert.equal(isPasswordStrong("NoDigits!!"), false);
    assert.equal(isPasswordStrong("NoSpecial12"), false);
    assert.equal(isPasswordStrong("SpaceOnly1 "), false);

    const over72Ascii = "Aa1!" + "x".repeat(69);
    const multiByteOver72 = "Aa1!" + "é".repeat(35);
    assert.equal(isPasswordStrong(over72Ascii), false);
    assert.equal(isPasswordStrong(multiByteOver72), false);

    const rules = evaluatePasswordRules("abc");
    assert.equal(rules.find((r) => r.id === "lower")?.met, true);
    assert.equal(rules.find((r) => r.id === "upper")?.met, false);
    assert.equal(rules.find((r) => r.id === "digit")?.met, false);
    assert.equal(rules.find((r) => r.id === "special")?.met, false);
});
