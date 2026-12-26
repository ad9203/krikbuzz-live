import test from "node:test";
import assert from "node:assert/strict";
import {
    MAX_ASK_LENGTH,
    MAX_ASK_HISTORY,
    validateAskQuestion,
    appendAskHistory,
    mapAskErrorMessage
} from "./askState.js";

test("validateAskQuestion rejects blank and oversized questions", () => {
    assert.ok(validateAskQuestion(""));
    assert.ok(validateAskQuestion("   "));
    assert.ok(validateAskQuestion(null));
    assert.ok(validateAskQuestion("a".repeat(MAX_ASK_LENGTH + 1)));
    assert.equal(validateAskQuestion("What is the current score?"), null);
    assert.equal(validateAskQuestion("a".repeat(MAX_ASK_LENGTH)), null);
});

test("appendAskHistory preserves order and caps history size", () => {
    let list = [];
    for (let i = 1; i <= MAX_ASK_HISTORY + 3; i++) {
        list = appendAskHistory(list, { id: i, question: `Q${i}`, answer: `A${i}` });
    }
    assert.equal(list.length, MAX_ASK_HISTORY);
    assert.equal(list[0].id, 4);
    assert.equal(list[list.length - 1].id, MAX_ASK_HISTORY + 3);
    assert.equal(appendAskHistory(list, null).length, MAX_ASK_HISTORY);
});

test("mapAskErrorMessage handles 400, 401, 403, 404, 429, 503, timeouts, and network errors", () => {
    assert.match(mapAskErrorMessage({ response: { status: 400, data: { message: "Question cannot be blank" } } }), /blank/i);
    assert.match(mapAskErrorMessage({ response: { status: 401 } }), /sign in/i);
    assert.match(mapAskErrorMessage({ response: { status: 403 } }), /FAN/i);
    assert.match(mapAskErrorMessage({ response: { status: 404 } }), /not be found/i);
    assert.match(mapAskErrorMessage({ response: { status: 429 } }), /5 questions/i);
    assert.match(mapAskErrorMessage({ response: { status: 503 } }), /unavailable/i);
    assert.match(mapAskErrorMessage({ code: "ECONNABORTED" }), /timed out/i);
    assert.match(mapAskErrorMessage({ code: "ETIMEDOUT" }), /timed out/i);
    assert.match(mapAskErrorMessage(new Error("Network error")), /Unable to reach/i);
});
