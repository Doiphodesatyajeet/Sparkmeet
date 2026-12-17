import test from "node:test";
import assert from "node:assert/strict";
import { Miniflare } from "miniflare";

test("Durable Object rate limiter enforces an exact limit under concurrent requests", async (t) => {
  const mf = new Miniflare({
    compatibilityDate: "2024-11-01",
    compatibilityFlags: ["nodejs_compat"],
    workers: [
      {
        name: "main",
        scriptPath: new URL("../src/index.js", import.meta.url).pathname,
        modules: true,
        modulesRules: [{ type: "ESModule", include: ["**/*.js"], fallthrough: true }],
        durableObjects: { RATE_LIMITER: "RateLimiterDO" },
      },
    ],
  });
  t.after(async () => mf.dispose());

  const namespace = await mf.getDurableObjectNamespace("RATE_LIMITER");
  const stub = namespace.get(namespace.idFromName("integration:alice"));
  const limit = 9;
  const responses = await Promise.all(
    Array.from({ length: 64 }, () =>
      stub.fetch("https://rate-limiter/check", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action: "check_and_increment", limit, windowMs: 60000 }),
      })
    )
  );

  const statuses = responses.map((response) => response.status);
  assert.equal(statuses.filter((status) => status === 200).length, limit);
  assert.equal(statuses.filter((status) => status === 429).length, 64 - limit);

  const independentStub = namespace.get(namespace.idFromName("integration:charlie"));
  const independentResponse = await independentStub.fetch("https://rate-limiter/check", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ action: "check_and_increment", limit: 1, windowMs: 60000 }),
  });
  assert.equal(independentResponse.status, 200);
});
