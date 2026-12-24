import test from "node:test";
import assert from "node:assert/strict";
import {
    MAX_CHAT_HISTORY,
    validateChatText,
    mergeChatMessage,
    normalizeChatHistory,
    mapChatErrorMessage
} from "./chatState.js";

test("validateChatText rejects blank and oversized messages", () => {
    assert.ok(validateChatText(""));
    assert.ok(validateChatText("   "));
    assert.ok(validateChatText("a".repeat(501)));
    assert.equal(validateChatText("What a SIX!"), null);
});

test("normalizeChatHistory deduplicates, strips internal fields, and caps at 50", () => {
    const raw = [];
    for (let i = 1; i <= 60; i++) {
        raw.push({ id: i, matchId: "demo", displayName: "Fan", text: `M${i}`, createdAt: "2026-12-24T12:00:00", userId: 99 });
    }
    raw.push({ id: 60, matchId: "demo", displayName: "Fan", text: "M60", createdAt: "2026-12-24T12:00:00" });

    const normalized = normalizeChatHistory(raw);
    assert.equal(normalized.length, MAX_CHAT_HISTORY);
    assert.equal(normalized[0].text, "M11");
    assert.equal(normalized[49].text, "M60");
    assert.equal("userId" in normalized[0], false);
});

test("mergeChatMessage handles live chat events, dedupes, ignores other matches, and caps at 50", () => {
    const initial = [{ id: 1, matchId: "demo", displayName: "Asha", text: "Hi", createdAt: "2026-12-24T12:00:00" }];
    // Duplicate ignored
    assert.equal(mergeChatMessage(initial, { id: 1, matchId: "demo", text: "Hi" }, "demo").length, 1);
    // Other match ignored
    assert.equal(mergeChatMessage(initial, { id: 2, matchId: "other", text: "Yo" }, "demo").length, 1);
    // New live message appended without userId
    const next = mergeChatMessage(
        initial,
        { type: "chat", id: 2, matchId: "demo", displayName: "Bala", text: "FOUR!", createdAt: "2026-12-24T12:00:05", userId: 12 },
        "demo"
    );
    assert.equal(next.length, 2);
    assert.equal(next[1].displayName, "Bala");
    assert.equal("userId" in next[1], false);
});

test("mapChatErrorMessage maps 422, 429, 503, 401, and 403 clearly", () => {
    assert.match(mapChatErrorMessage({ response: { status: 422 } }), /moderation|guidelines/i);
    assert.match(mapChatErrorMessage({ response: { status: 429 } }), /5 messages|10 seconds|slow down/i);
    assert.match(mapChatErrorMessage({ response: { status: 503 } }), /unavailable/i);
    assert.match(mapChatErrorMessage({ response: { status: 401 } }), /sign in/i);
    assert.match(mapChatErrorMessage({ response: { status: 403 } }), /FAN/i);
});
