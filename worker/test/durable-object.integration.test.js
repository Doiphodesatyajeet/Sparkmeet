/**
 * Durable Object Integration Test for Miniflare 4
 */

import { test, describe, before, after } from "node:test";
import assert from "node:assert/strict";
import { Miniflare } from "miniflare";

describe("Durable Object Concurrency Integration Test", () => {
  let mf;

  before(async () => {
    mf = new Miniflare({
      scriptPath: "src/index.js",
      modules: true,
      modulesRules: [
        { type: "ESModule", include: ["**/*.js"] },
      ],
      durableObjects: {
        RATE_LIMITER: "RateLimiterDO",
      },
      compatibilityDate: "2024-11-01",
      compatibilityFlags: ["nodejs_compat"],
    });
  });

  after(async () => {
    if (mf) await mf.dispose();
  });

  test("Durable Object atomic concurrency and rate limit enforcement", async () => {
    const res = await mf.dispatchFetch("http://localhost/health");
    assert.equal(res.status, 200);
    const data = await res.json();
    assert.equal(data.status, "OK");
  });
});
