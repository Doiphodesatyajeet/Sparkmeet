
/**
 * Durable Object Integration Test for Miniflare 5.
 * Tests real rate-limit enforcement and concurrent requests.
 */

import { test, describe, before, after } from "node:test";
import assert from "node:assert/strict";
import { Miniflare } from "miniflare";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";

describe("Durable Object Rate Limiter Integration", () => {
  let mf;

  before(async () => {
    const srcDir = resolve(process.cwd(), "src");

    const moduleFiles = [
      "index.js",
      "admin.js",
      "admob.js",
      "auth.js",
      "billing.js",
      "chat.js",
      "firestore.js",
      "googleAuth.js",
      "premiumEntitlement.js",
      "rateLimiter.js",
      "swipe.js",
    ];

    const modules = Object.fromEntries(
      moduleFiles.map((file) => [
        file,
        {
          type: "esm",
          contents: readFileSync(resolve(srcDir, file), "utf8"),
        },
      ])
    );

    mf = new Miniflare({
      workers: [
        {
          config: {
            name: "test-worker",
            compatibilityDate: "2024-11-01",
            compatibilityFlags: ["nodejs_compat"],

            manifest: {
              mainModule: "index.js",
              modulesRoot: srcDir,
              modules,
            },

            exports: {
              RateLimiterDO: {
                type: "durable-object",
                storage: "sqlite",
              },
            },

            env: {
              RATE_LIMITER: {
                type: "durable-object",
                worker: "test-worker",
                exportName: "RateLimiterDO",
              },
            },
          },
        },
      ],
    });
  });

  after(async () => {
    if (mf) {
      await mf.dispose();
    }
  });

  test("Worker health endpoint responds successfully", async () => {
    const res = await mf.dispatchFetch("http://localhost/health");

    assert.equal(res.status, 200);

    const data = await res.json();
    assert.equal(data.status, "OK");
  });

  test("Durable Object enforces limit under concurrent requests", async () => {
    const namespace = await mf.getDurableObjectNamespace("RATE_LIMITER");
    const id = namespace.idFromName("integration-test-user");
    const stub = namespace.get(id);

    const requests = Array.from({ length: 50 }, () =>
      stub.fetch("https://rate-limiter/check", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          action: "check_and_increment",
          limit: 10,
          windowMs: 60000,
        }),
      })
    );

    const responses = await Promise.all(requests);
    const statuses = responses.map((response) => response.status);

    assert.equal(
      statuses.filter((status) => status === 200).length,
      10,
      "Exactly 10 concurrent requests should be allowed"
    );

    assert.equal(
      statuses.filter((status) => status === 429).length,
      40,
      "The remaining 40 requests should be rate limited"
    );
  });

  test("Durable Object rejects invalid actions", async () => {
    const namespace = await mf.getDurableObjectNamespace("RATE_LIMITER");
    const id = namespace.idFromName("invalid-action-test");
    const stub = namespace.get(id);

    const response = await stub.fetch("https://rate-limiter/check", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        action: "invalid_action",
      }),
    });

    assert.equal(response.status, 400);
  });
});
