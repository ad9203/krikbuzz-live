import test from "node:test";
import assert from "node:assert/strict";
import api from "./api.js";
import { controlSimulator, getSimulatorStatus } from "./adminService.js";

test("adminService calls POST /matches/{matchId}/simulate with exact action payloads", async () => {
    const calls = [];
    const originalPost = api.post;
    api.post = async (url, body, config) => {
        calls.push({ url, body, config });
        return { data: { matchId: "demo", action: body.action, running: body.action === "start" } };
    };

    try {
        const controller = new AbortController();
        const statusRes = await getSimulatorStatus("demo", controller.signal);
        assert.equal(statusRes.action, "status");

        await controlSimulator("demo", "start");
        await controlSimulator("demo", "stop");
        await controlSimulator("demo", "step");

        assert.deepEqual(
            calls.map((c) => ({ url: c.url, action: c.body.action })),
            [
                { url: "/matches/demo/simulate", action: "status" },
                { url: "/matches/demo/simulate", action: "start" },
                { url: "/matches/demo/simulate", action: "stop" },
                { url: "/matches/demo/simulate", action: "step" }
            ]
        );
        assert.equal(calls[0].config.signal, controller.signal);
    } finally {
        api.post = originalPost;
    }
});
