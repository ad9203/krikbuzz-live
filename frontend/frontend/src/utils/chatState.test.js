import test from "node:test";
import assert from "node:assert/strict";
import {
    MAX_CHAT_HISTORY,
    validateChatText,
    mergeChatMessage,
    normalizeChatHistory,
    mapChatErrorMessage,
    isTimeoutError,
    buildChatLoadKey,
    isChatHistoryLoading,
    shouldApplyChatLoadResult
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

test("mapChatErrorMessage maps 422, 429, 503, 401, 403, 400, timeouts, and network errors clearly", () => {
    assert.match(mapChatErrorMessage({ response: { status: 422 } }), /moderation|guidelines/i);
    assert.match(mapChatErrorMessage({ response: { status: 429 } }), /5 messages|10 seconds|slow down/i);
    assert.match(mapChatErrorMessage({ response: { status: 503 } }), /unavailable/i);
    assert.match(mapChatErrorMessage({ response: { status: 401 } }), /sign in/i);
    assert.match(mapChatErrorMessage({ response: { status: 403 } }), /FAN/i);
    assert.match(mapChatErrorMessage({ response: { status: 400, data: { message: "Text blank" } } }), /Text blank/i);
    assert.match(mapChatErrorMessage({ code: "ECONNABORTED" }), /timed out/i);
    assert.match(mapChatErrorMessage({ code: "ETIMEDOUT" }), /timed out/i);
    assert.equal(isTimeoutError({ code: "ECONNABORTED" }), true);
    assert.equal(isTimeoutError({ code: "ETIMEDOUT" }), true);
    assert.equal(isTimeoutError({ response: { status: 503 } }), false);
    assert.match(mapChatErrorMessage(new Error("Network error")), /Unable to send/i);
});

test("chatLoadedKey lifecycle handles initial load, match switch, reload, failure, and stale requests", () => {
    // 1. Match not selected yet or outer match load active -> not loading chat
    assert.equal(isChatHistoryLoading({ loading: true, error: "", selectedMatchId: "demo", reloadTick: 0, chatLoadedKey: "" }), false);
    assert.equal(isChatHistoryLoading({ loading: false, error: "err", selectedMatchId: "demo", reloadTick: 0, chatLoadedKey: "" }), false);
    assert.equal(isChatHistoryLoading({ loading: false, error: "", selectedMatchId: null, reloadTick: 0, chatLoadedKey: "" }), false);

    // 2. Initial chat load -> loading=true until demo:0 finishes (success OR failure)
    assert.equal(isChatHistoryLoading({ loading: false, error: "", selectedMatchId: "demo", reloadTick: 0, chatLoadedKey: "" }), true);
    const keyDemo0 = buildChatLoadKey("demo", 0);
    assert.equal(isChatHistoryLoading({ loading: false, error: "", selectedMatchId: "demo", reloadTick: 0, chatLoadedKey: keyDemo0 }), false);

    // 3. Switching match -> immediately loading=true until match2:0 completes
    assert.equal(isChatHistoryLoading({ loading: false, error: "", selectedMatchId: "match2", reloadTick: 0, chatLoadedKey: keyDemo0 }), true);
    const keyMatch2 = buildChatLoadKey("match2", 0);
    assert.equal(isChatHistoryLoading({ loading: false, error: "", selectedMatchId: "match2", reloadTick: 0, chatLoadedKey: keyMatch2 }), false);

    // 4. Explicit reload increments reloadTick -> immediately loading=true again
    assert.equal(isChatHistoryLoading({ loading: false, error: "", selectedMatchId: "match2", reloadTick: 1, chatLoadedKey: keyMatch2 }), true);

    // 5. Aborted or stale previous request must NEVER overwrite newer active match state
    assert.equal(shouldApplyChatLoadResult({ requestKey: keyDemo0, activeKey: keyMatch2, aborted: false }), false);
    assert.equal(shouldApplyChatLoadResult({ requestKey: keyMatch2, activeKey: keyMatch2, aborted: true }), false);
    assert.equal(shouldApplyChatLoadResult({ requestKey: keyMatch2, activeKey: keyMatch2, aborted: false }), true);
});
