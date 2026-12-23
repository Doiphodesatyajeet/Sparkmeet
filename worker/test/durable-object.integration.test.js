/**
 * Durable Object Integration Tests (Miniflare 4 + RateLimiterDO + Worker HTTP routes)
 *
 * Tests real Cloudflare Worker + RateLimiterDO runtime execution via Miniflare 4:
 * 1. Health endpoint and DO-backed POST /api/v1/createRewardedAdSession (10 allowed, 11th -> 429)
 * 2. Concurrent burst requests against the same user DO instance (strictly 10 allowed, excess -> 429)
 * 3. Per-user DO isolation & window expiry/reset verification
 * 4. Fail-closed HTTP 503 RATE_LIMITER_UNAVAILABLE when RATE_LIMITER binding is missing or unavailable
 */

import { test, describe, before, after } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { Miniflare } from "miniflare";

function toBase64Url(input) {
  let bytes;
  if (typeof input === "string") bytes = new TextEncoder().encode(input);
  else if (input instanceof Uint8Array) bytes = input;
  else if (input instanceof ArrayBuffer) bytes = new Uint8Array(input);
  else bytes = new TextEncoder().encode(JSON.stringify(input));

  let binary = "";
  for (let i = 0; i < bytes.byteLength; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function arrayBufferToPkcs8Pem(buf) {
  const bytes = new Uint8Array(buf);
  let binary = "";
  for (let i = 0; i < bytes.byteLength; i++) binary += String.fromCharCode(bytes[i]);
  const b64 = btoa(binary);
  const lines = b64.match(/.{1,64}/g) || [];
  return `-----BEGIN PRIVATE KEY-----\n${lines.join("\n")}\n-----END PRIVATE KEY-----`;
}

async function createSignedJwt(payload, privateKey, kid = "do-test-kid-1") {
  const headerB64 = toBase64Url({ alg: "RS256", kid, typ: "JWT" });
  const payloadB64 = toBase64Url(payload);
  const unsigned = `${headerB64}.${payloadB64}`;
  const sig = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    new TextEncoder().encode(unsigned)
  );
  return `${unsigned}.${toBase64Url(sig)}`;
}

describe("Durable Object Concurrency & Route Integration Tests (Miniflare 4)", () => {
  const workerScriptPath = fileURLToPath(new URL("../src/index.js", import.meta.url));
  let mf;
  let mfNoBinding;
  let keyPair;
  let publicJwk;
  let committedSessions = [];

  before(async () => {
    keyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"]
    );
    publicJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
    publicJwk.kid = "do-test-kid-1";
    publicJwk.alg = "RS256";
    publicJwk.use = "sig";

    const pkcs8 = await crypto.subtle.exportKey("pkcs8", keyPair.privateKey);
    const pemKey = arrayBufferToPkcs8Pem(pkcs8);

    const outboundService = async (request) => {
      const url = new URL(request.url);

      // Google Firebase JWKS
      if (
        url.hostname === "www.googleapis.com" &&
        url.pathname.includes("/service_accounts/v1/jwk/securetoken")
      ) {
        return new Response(JSON.stringify({ keys: [publicJwk] }), {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "Cache-Control": "public, max-age=3600",
          },
        });
      }

      // Google OAuth2 Access Token endpoint
      if (url.hostname === "oauth2.googleapis.com" && url.pathname === "/token") {
        return new Response(
          JSON.stringify({
            access_token: "mock_do_gcp_access_token",
            token_type: "Bearer",
            expires_in: 3600,
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }

      // Firestore REST API
      if (url.hostname === "firestore.googleapis.com") {
        if (request.method === "POST" && url.pathname.endsWith(":commit")) {
          const body = await request.json().catch(() => ({}));
          for (const w of body.writes || []) {
            if (w.update?.name) {
              committedSessions.push(w.update.name);
            }
          }
          return new Response(
            JSON.stringify({
              writeResults: (body.writes || []).map(() => ({
                updateTime: new Date().toISOString(),
              })),
            }),
            { status: 200, headers: { "Content-Type": "application/json" } }
          );
        }

        if (request.method === "GET") {
          if (url.pathname.endsWith("/private/details")) {
            return new Response(JSON.stringify({ error: { code: 404, status: "NOT_FOUND" } }), {
              status: 404,
              headers: { "Content-Type": "application/json" },
            });
          }
          // Return an active Free user document for any /documents/users/{uid} GET
          const segments = url.pathname.split("/");
          const uid = segments[segments.length - 1];
          return new Response(
            JSON.stringify({
              name: `projects/zivox-430e7/databases/(default)/documents/users/${uid}`,
              fields: {
                userId: { stringValue: uid },
                isPremium: { booleanValue: false },
                premiumStatus: { booleanValue: false },
                isBanned: { booleanValue: false },
                isSuspended: { booleanValue: false },
              },
            }),
            { status: 200, headers: { "Content-Type": "application/json" } }
          );
        }
      }

      return new Response(`Unexpected outbound fetch: ${request.url}`, { status: 500 });
    };

    const sharedBindings = {
      FIREBASE_PROJECT_ID: "zivox-430e7",
      PACKAGE_NAME: "com.aistudio.sparkmeet.app",
      GCP_CLIENT_EMAIL: "test-worker@zivox-430e7.iam.gserviceaccount.com",
      GCP_PRIVATE_KEY: pemKey,
    };

    mf = new Miniflare({
      scriptPath: workerScriptPath,
      modules: true,
      modulesRules: [{ type: "ESModule", include: ["**/*.js"] }],
      durableObjects: {
        RATE_LIMITER: "RateLimiterDO",
      },
      bindings: sharedBindings,
      outboundService,
      compatibilityDate: "2024-11-01",
      compatibilityFlags: ["nodejs_compat"],
    });

    mfNoBinding = new Miniflare({
      scriptPath: workerScriptPath,
      modules: true,
      modulesRules: [{ type: "ESModule", include: ["**/*.js"] }],
      durableObjects: {},
      bindings: sharedBindings,
      outboundService,
      compatibilityDate: "2024-11-01",
      compatibilityFlags: ["nodejs_compat"],
    });
  });

  after(async () => {
    if (mf) await mf.dispose();
    if (mfNoBinding) await mfNoBinding.dispose();
  });

  test("1. Worker /health check and createRewardedAdSession 10-per-minute DO limit + 11th 429 rejection", async () => {
    const healthRes = await mf.dispatchFetch("http://localhost/health");
    assert.equal(healthRes.status, 200);
    const healthData = await healthRes.json();
    assert.equal(healthData.status, "OK");

    committedSessions = [];
    const nowSec = Math.floor(Date.now() / 1000);
    const userToken = await createSignedJwt(
      {
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub: "do_route_user_1",
        exp: nowSec + 3600,
      },
      keyPair.privateKey
    );

    // 10 requests allowed within 60s window
    for (let i = 0; i < 10; i++) {
      const res = await mf.dispatchFetch("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${userToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ purpose: "SWIPES" }),
      });
      assert.equal(res.status, 200, `Request ${i + 1} should succeed`);
      const data = await res.json();
      assert.equal(data.success, true);
      assert.ok(data.sessionId.startsWith("ssv_"));
    }

    // 11th request must be rejected with HTTP 429 RATE_LIMIT_EXCEEDED
    const blockedRes = await mf.dispatchFetch("http://localhost/api/v1/createRewardedAdSession", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ purpose: "SWIPES" }),
    });
    assert.equal(blockedRes.status, 429);
    const blockedData = await blockedRes.json();
    assert.equal(blockedData.code, "RATE_LIMIT_EXCEEDED");
    assert.equal(committedSessions.length, 10);
  });

  test("2. Concurrent burst requests against RateLimiterDO enforce atomic ceiling of 10", async () => {
    committedSessions = [];
    const nowSec = Math.floor(Date.now() / 1000);
    const burstUserToken = await createSignedJwt(
      {
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub: "do_burst_user_2",
        exp: nowSec + 3600,
      },
      keyPair.privateKey
    );

    const responses = await Promise.all(
      Array.from({ length: 15 }, () =>
        mf.dispatchFetch("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${burstUserToken}`,
            "Content-Type": "application/json",
          },
          body: JSON.stringify({ purpose: "MESSAGES" }),
        })
      )
    );

    const okCount = responses.filter((r) => r.status === 200).length;
    const rateLimitedCount = responses.filter((r) => r.status === 429).length;
    assert.equal(okCount, 10, "Strictly 10 concurrent requests should pass");
    assert.equal(rateLimitedCount, 5, "Remaining 5 concurrent requests should receive 429");
    assert.equal(committedSessions.length, 10);
  });

  test("3. RateLimiterDO window expiry resets counter and allows fresh requests", async () => {
    const ns = await mf.getDurableObjectNamespace("RATE_LIMITER");
    const stub = ns.get(ns.idFromName("rewarded_ad_session:do_window_reset_user"));

    // Use a 120ms window with limit 2 inside the real RateLimiterDO
    const r1 = await stub.fetch("https://rate-limiter/check", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "check_and_increment", limit: 2, windowMs: 120 }),
    });
    assert.equal(r1.status, 200);
    assert.equal((await r1.json()).count, 1);

    const r2 = await stub.fetch("https://rate-limiter/check", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "check_and_increment", limit: 2, windowMs: 120 }),
    });
    assert.equal(r2.status, 200);
    assert.equal((await r2.json()).count, 2);

    const r3 = await stub.fetch("https://rate-limiter/check", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "check_and_increment", limit: 2, windowMs: 120 }),
    });
    assert.equal(r3.status, 429);

    // Wait past windowMs and verify counter resets to 1
    await new Promise((resolve) => setTimeout(resolve, 160));

    const r4 = await stub.fetch("https://rate-limiter/check", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "check_and_increment", limit: 2, windowMs: 120 }),
    });
    assert.equal(r4.status, 200);
    const r4Data = await r4.json();
    assert.equal(r4Data.allowed, true);
    assert.equal(r4Data.count, 1);
  });

  test("4. Missing RATE_LIMITER DO binding fails closed with HTTP 503 (never 400 or 200)", async () => {
    committedSessions = [];
    const nowSec = Math.floor(Date.now() / 1000);
    const userToken = await createSignedJwt(
      {
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub: "do_missing_binding_user",
        exp: nowSec + 3600,
      },
      keyPair.privateKey
    );

    const res = await mfNoBinding.dispatchFetch("http://localhost/api/v1/createRewardedAdSession", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${userToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ purpose: "SWIPES" }),
    });
    assert.equal(res.status, 503);
    const data = await res.json();
    assert.equal(data.code, "RATE_LIMITER_UNAVAILABLE");
    assert.match(data.error, /unavailable/i);
    assert.equal(committedSessions.length, 0);
  });
});
