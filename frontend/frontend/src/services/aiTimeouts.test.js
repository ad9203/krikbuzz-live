import test from "node:test";
import assert from "node:assert/strict";
import api from "./api.js";
import {
    CHAT_REQUEST_TIMEOUT_MS,
    getChatHistory,
    sendChatMessage
} from "./chatService.js";
import {
    ASK_REQUEST_TIMEOUT_MS,
    askMatchQuestion
} from "./askService.js";

test("global Axios timeout stays 10000 ms while Chat/Ask POST use AI fallback timeouts", async () => {
    assert.equal(api.defaults.timeout, 10000);
    assert.equal(CHAT_REQUEST_TIMEOUT_MS, 20000);
    assert.equal(ASK_REQUEST_TIMEOUT_MS, 22000);

    const originalPost = api.post;
    const originalGet = api.get;
    const capturedPosts = [];
    const capturedGets = [];

    api.post = async (url, data, config) => {
        capturedPosts.push({ url, data, config });
        return { data: { ok: true } };
    };
    api.get = async (url, config) => {
        capturedGets.push({ url, config });
        return { data: [] };
    };

    try {
        await sendChatMessage("demo", "Great shot!");
        await askMatchQuestion("demo", "What is the score?");
        await getChatHistory("demo");
    } finally {
        api.post = originalPost;
        api.get = originalGet;
    }

    assert.equal(capturedPosts.length, 2);
    assert.equal(capturedPosts[0].url, "/matches/demo/chat");
    assert.deepEqual(capturedPosts[0].data, { text: "Great shot!" });
    assert.equal(capturedPosts[0].config?.timeout, 20000);

    assert.equal(capturedPosts[1].url, "/matches/demo/ask");
    assert.deepEqual(capturedPosts[1].data, { question: "What is the score?" });
    assert.equal(capturedPosts[1].config?.timeout, 22000);

    // Ordinary REST / chat history keeps global default timeout (no per-request override)
    assert.equal(capturedGets.length, 1);
    assert.equal(capturedGets[0].url, "/matches/demo/chat");
    assert.equal(capturedGets[0].config?.timeout, undefined);
});
