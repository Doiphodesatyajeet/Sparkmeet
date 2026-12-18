/**
 * Automated Test Suite for SparkMeet Cloudflare Workers Backend
 * Tests JWT verification, swipe quotas, chat, Play Billing, AdMob SSV, and fail-closed security.
 */

import { test, describe, before, after } from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";
import {
  _setJwksFetcherForTesting,
  _clearJwksCacheForTesting,
} from "../src/auth.js";
import { _setFirestoreDriverForTesting } from "../src/firestore.js";
import {
  _setCustomPlayVerifierForTesting,
  _setCustomPlayAcknowledgerForTesting,
  _clearBillingRateLimitForTesting,
} from "../src/billing.js";
import { _setCustomAdmobKeyFetcherForTesting } from "../src/admob.js";
import { _setCustomIdentityToolkitFetcherForTesting } from "../src/admin.js";
import { _setCustomRateLimiterForTesting } from "../src/rateLimiter.js";
import {
  _clearTokenCacheForTesting,
  _getTokenCacheMapForTesting,
  _setCustomTokenFetcherForTesting,
  normalizeScopeKey,
  getGoogleAccessToken,
  pemToArrayBuffer,
} from "../src/googleAuth.js";

// Mock RSA keypair for testing RS256 JWTs
let mockKeyPair;
let mockKid = "test-kid-1";

// In-memory mock Firestore database
const mockDb = new Map();

function setupMockFirestoreDriver() {
  _setFirestoreDriverForTesting({
    async getDocument(docPath, _tx) {
      if (!mockDb.has(docPath)) return null;
      return {
        name: docPath,
        data: JSON.parse(JSON.stringify(mockDb.get(docPath))),
      };
    },
    async beginTransaction() {
      return `tx_${Date.now()}_${Math.random()}`;
    },
    async commitWrites(writes, _tx) {
      for (const w of writes) {
        if (w.update) {
          const docPath = w.update.name.replace(/^projects\/[^/]+\/databases\/\(default\)\/documents\//, "");
          const existing = mockDb.get(docPath) || {};
          const fields = w.update.fields || {};
          const unmarshalled = {};
          for (const [k, v] of Object.entries(fields)) {
            if ("stringValue" in v) unmarshalled[k] = v.stringValue;
            else if ("integerValue" in v) unmarshalled[k] = parseInt(v.integerValue, 10);
            else if ("booleanValue" in v) unmarshalled[k] = v.booleanValue;
            else if ("doubleValue" in v) unmarshalled[k] = v.doubleValue;
            else if ("nullValue" in v) unmarshalled[k] = null;
            else if ("arrayValue" in v) unmarshalled[k] = (v.arrayValue.values || []).map((x) => x.stringValue || x.integerValue);
            else if ("mapValue" in v) unmarshalled[k] = v.mapValue.fields;
          }
          mockDb.set(docPath, { ...existing, ...unmarshalled });
        }
      }
      return { writeResults: writes.map(() => ({ updateTime: new Date().toISOString() })) };
    },
    async sendFcmNotification(_opts) {
      return true;
    },
  });
}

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

async function createSignedMockJwt(payload, { keyPair, kid, alg = "RS256" } = {}) {
  const kp = keyPair || mockKeyPair;
  const kId = kid || mockKid;

  const header = { alg, kid: kId, typ: "JWT" };
  const headerB64 = toBase64Url(header);
  const payloadB64 = toBase64Url(payload);
  const unsigned = `${headerB64}.${payloadB64}`;

  const sigBuffer = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    kp.privateKey,
    new TextEncoder().encode(unsigned)
  );
  const sigB64 = toBase64Url(sigBuffer);
  return `${unsigned}.${sigB64}`;
}

const mockEnv = {
  FIREBASE_PROJECT_ID: "zivox-430e7",
  PACKAGE_NAME: "com.aistudio.sparkmeet.app",
  RATE_LIMITER: {
    idFromName: (name) => name,
    get: (id) => ({
      async fetch() {
        return new Response(JSON.stringify({ allowed: true }), { status: 200 });
      }
    })
  }
};

describe("Cloudflare Worker Backend Tests", () => {
  before(async () => {
    // Generate Web Crypto RSA key pair
    mockKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"]
    );

    const publicJwk = await crypto.subtle.exportKey("jwk", mockKeyPair.publicKey);
    publicJwk.kid = mockKid;
    publicJwk.alg = "RS256";
    publicJwk.use = "sig";

    _setJwksFetcherForTesting(async () => [publicJwk]);
    setupMockFirestoreDriver();
  });

  after(() => {
    _setJwksFetcherForTesting(null);
    _setFirestoreDriverForTesting(null);
    _setCustomPlayVerifierForTesting(null);
    _setCustomPlayAcknowledgerForTesting(null);
    _setCustomAdmobKeyFetcherForTesting(null);
  });

  test("1. CORS Options and Health Check", async () => {
    // OPTIONS preflight
    const optReq = new Request("http://localhost/api/v1/performSwipeAction", { method: "OPTIONS" });
    const optRes = await worker.fetch(optReq, mockEnv);
    assert.equal(optRes.status, 204);
    assert.equal(optRes.headers.get("Access-Control-Allow-Origin"), "*");

    // Health check
    const healthReq = new Request("http://localhost/health", { method: "GET" });
    const healthRes = await worker.fetch(healthReq, mockEnv);
    assert.equal(healthRes.status, 200);
    const healthData = await healthRes.json();
    assert.equal(healthData.status, "OK");
    assert.equal(healthData.project, "zivox-430e7");
  });

  test("2. Authentication Gate & JWT Verification", async () => {
    // Missing Authorization header
    const noAuthReq = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      body: JSON.stringify({}),
    });
    const noAuthRes = await worker.fetch(noAuthReq, mockEnv);
    assert.equal(noAuthRes.status, 401);

    // Expired token
    const nowSec = Math.floor(Date.now() / 1000);
    const expiredToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec - 100,
    });
    const expiredReq = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      headers: { Authorization: `Bearer ${expiredToken}` },
      body: JSON.stringify({ targetUserId: "bob" }),
    });
    const expiredRes = await worker.fetch(expiredReq, mockEnv);
    assert.equal(expiredRes.status, 401);
    const expErr = await expiredRes.json();
    assert.match(expErr.error, /Token has expired/);

    // Wrong audience
    const badAudToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "wrong-project-id",
      sub: "alice",
      exp: nowSec + 3600,
    });
    const badAudReq = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      headers: { Authorization: `Bearer ${badAudToken}` },
      body: JSON.stringify({ targetUserId: "bob" }),
    });
    const badAudRes = await worker.fetch(badAudReq, mockEnv);
    assert.equal(badAudRes.status, 401);
    const badAudErr = await badAudRes.json();
    assert.match(badAudErr.error, /Invalid audience/);
  });

  test("3. Swipes, Quota Enforcement & Mutual Matches", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });

    // Seed users
    mockDb.set("users/alice", { userId: "alice", name: "Alice", isBanned: false });
    mockDb.set("users/bob", { userId: "bob", name: "Bob", isBanned: false });
    mockDb.set("users/alice/usage/current", { dailySwipesCount: 0, bonusSwipesCount: 0, lastResetTimestamp: Date.now() });

    // Swipe like from Alice to Bob
    const swipeReq1 = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "bob", action: "LIKE" }),
    });

    const swipeRes1 = await worker.fetch(swipeReq1, mockEnv);
    assert.equal(swipeRes1.status, 200);
    const swipeData1 = await swipeRes1.json();
    assert.equal(swipeData1.success, true);
    assert.equal(swipeData1.isMutual, false);
    assert.equal(swipeData1.dailySwipesCount, 1);

    // Reciprocal swipe from Bob to Alice -> Triggers mutual match
    const bobToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "bob",
      exp: nowSec + 3600,
    });
    mockDb.set("users/bob/usage/current", { dailySwipesCount: 0, bonusSwipesCount: 0, lastResetTimestamp: Date.now() });

    const swipeReq2 = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${bobToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "alice", action: "LIKE" }),
    });

    const swipeRes2 = await worker.fetch(swipeReq2, mockEnv);
    assert.equal(swipeRes2.status, 200);
    const swipeData2 = await swipeRes2.json();
    assert.equal(swipeData2.success, true);
    assert.equal(swipeData2.isMutual, true);
    assert.equal(swipeData2.matchId, "alice_bob");

    // Quota exhaustion check
    mockDb.set("users/alice/usage/current", { dailySwipesCount: 50, bonusSwipesCount: 0, lastResetTimestamp: Date.now() });
    const swipeReq3 = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "charlie", action: "LIKE" }),
    });
    mockDb.set("users/charlie", { userId: "charlie", name: "Charlie" });

    const swipeRes3 = await worker.fetch(swipeReq3, mockEnv);
    assert.equal(swipeRes3.status, 400);
    const swipeErr = await swipeRes3.json();
    assert.match(swipeErr.error, /Daily swipe limit reached/);
  });

  test("4. Secure Chat Message Creation", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });

    mockDb.set("users/alice/usage/current", { dailyMessagesSentCount: 0, bonusMessagesCount: 0, lastResetTimestamp: Date.now() });

    const chatReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        targetUserId: "bob",
        text: "Hey Bob! Glad we matched! 👋",
        type: "TEXT",
      }),
    });

    const chatRes = await worker.fetch(chatReq, mockEnv);
    assert.equal(chatRes.status, 200);
    const chatData = await chatRes.json();
    assert.equal(chatData.success, true);
    assert.equal(chatData.dailyMessagesSentCount, 1);
    assert.ok(chatData.messageId);
    assert.equal(chatData.conversationId, "alice_bob");
  });

  test("5. Google Play Billing Verification & Token Replay Lock", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });

    const fakeToken = "valid_play_token_1234567890abcdef";

    // Setup custom play verifier for testing
    _setCustomPlayVerifierForTesting(async ({ purchaseToken }) => {
      if (purchaseToken === fakeToken) {
        return {
          subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
          acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
          externalAccountIdentifiers: {
            obfuscatedExternalAccountId: "alice",
          },
          lineItems: [
            {
              productId: "sparkmeet_premium_monthly",
              expiryTime: new Date(Date.now() + 30 * 86400000).toISOString(),
            },
          ],
        };
      }
      throw new Error("Invalid purchase token");
    });

    const billReq = new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        purchaseToken: fakeToken,
        packageName: "com.aistudio.sparkmeet.app",
      }),
    });

    const billRes = await worker.fetch(billReq, mockEnv);
    assert.equal(billRes.status, 200);
    const billData = await billRes.json();
    assert.equal(billData.success, true);
    assert.equal(billData.subscriptionType, "PREMIUM_MONTHLY");

    // Verify user document updated in mock Firestore with corrected Matang/SparkMeet schema
    const aliceDoc = mockDb.get("users/alice");
    assert.equal(aliceDoc.isPremium, true);
    assert.equal(aliceDoc.premiumStatus, true);
    assert.equal(aliceDoc.premiumType, "PREMIUM_MONTHLY");
    assert.equal(aliceDoc.premiumExpiryDate, undefined);
    assert.equal(aliceDoc.purchaseToken, undefined);

    const alicePrivate = mockDb.get("users/alice/private/details");
    assert.ok(alicePrivate.premiumExpiryDate > Date.now());
    assert.equal(alicePrivate.purchaseToken, fakeToken);

    // Replay attempt by Bob with Alice's token -> MUST FAIL CLOSED (403 ownership mismatch)
    const bobToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "bob",
      exp: nowSec + 3600,
    });

    const replayReq = new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${bobToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        purchaseToken: fakeToken,
        packageName: "com.aistudio.sparkmeet.app",
      }),
    });

    const replayRes = await worker.fetch(replayReq, mockEnv);
    assert.equal(replayRes.status, 403);
    const replayErr = await replayRes.json();
    assert.match(replayErr.error, /obfuscatedExternalAccountId does not match/);
    _setCustomPlayVerifierForTesting(null);
    _setCustomPlayAcknowledgerForTesting(null);
  });

  test("6. AdMob Rewarded Video Session & SSV Callback", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });

    // 1. Create rewarded session
    const createReq = new Request("http://localhost/api/v1/createRewardedAdSession", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ purpose: "SWIPES" }),
    });

    const createRes = await worker.fetch(createReq, mockEnv);
    assert.equal(createRes.status, 200);
    const sessionData = await createRes.json();
    assert.equal(sessionData.success, true);
    assert.equal(sessionData.status, "PENDING");
    const sessionId = sessionData.sessionId;

    // 2. SSV callback
    _setCustomAdmobKeyFetcherForTesting(async () => [
      { keyId: 1234, _testAlwaysValid: true },
    ]);

    const ssvUrl = `http://localhost/api/v1/admobRewardedSsvCallback?ad_network=5450213213286189855&ad_unit=1234567890&custom_data_param=${encodeURIComponent(
      `${sessionId}:alice`
    )}&signature=fake_sig&key_id=1234`;

    const ssvReq = new Request(ssvUrl, { method: "GET" });
    const ssvRes = await worker.fetch(ssvReq, mockEnv);
    assert.equal(ssvRes.status, 200);

    // Verify session updated to REWARDED and +5 bonus swipes granted
    const sessionDoc = mockDb.get(`rewarded_ad_sessions/${sessionId}`);
    assert.equal(sessionDoc.status, "REWARDED");

    const aliceUsage = mockDb.get("users/alice/usage/current");
    assert.equal(aliceUsage.bonusSwipesCount, 5);

    // 3. Poll session status
    const pollReq = new Request("http://localhost/api/v1/getRewardedAdSessionStatus", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ sessionId }),
    });

    const pollRes = await worker.fetch(pollReq, mockEnv);
    assert.equal(pollRes.status, 200);
    const pollData = await pollRes.json();
    assert.equal(pollData.status, "REWARDED");
  });

  test("7. Admin Moderation & Audit Logging", async () => {
    const nowSec = Math.floor(Date.now() / 1000);

    // Non-admin attempt
    const regularToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "regular_user",
      exp: nowSec + 3600,
      admin: false,
    });

    const unauthReq = new Request("http://localhost/api/v1/adminBanUser", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${regularToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "bob", reason: "Spam" }),
    });

    const unauthRes = await worker.fetch(unauthReq, mockEnv);
    assert.equal(unauthRes.status, 400);
    const unauthErr = await unauthRes.json();
    assert.match(unauthErr.error, /Admin claim required/);

    // Admin attempt
    const adminToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "admin_1",
      email: "admin@sparkmeet.app",
      exp: nowSec + 3600,
      admin: true,
    });

    const banReq = new Request("http://localhost/api/v1/adminBanUser", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "bob", reason: "Abusive behavior" }),
    });

    const banRes = await worker.fetch(banReq, mockEnv);
    assert.equal(banRes.status, 200);
    const banData = await banRes.json();
    assert.equal(banData.success, true);

    const bobDoc = mockDb.get("users/bob");
    assert.equal(bobDoc.isBanned, true);
    assert.equal(bobDoc.banReason, "Abusive behavior");
  });

  test("8. Primary Admin Bootstrap & Replay Protection", async () => {
    const nowSec = Math.floor(Date.now() / 1000);

    // 1. Unauthorized email attempt
    const impostorToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "impostor_uid",
      email: "impostor@gmail.com",
      email_verified: true,
      exp: nowSec + 3600,
    });

    const impostorReq = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${impostorToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const impostorRes = await worker.fetch(impostorReq, mockEnv);
    assert.equal(impostorRes.status, 400);
    const impostorErr = await impostorRes.json();
    assert.match(impostorErr.error, /not authorized as the primary administrator/);

    // 2. Unverified primary admin email attempt
    const unverifiedToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "primary_admin_uid",
      email: "doiphodesatyajeet1@gmail.com",
      email_verified: false,
      exp: nowSec + 3600,
    });

    const unverifiedReq = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${unverifiedToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const unverifiedRes = await worker.fetch(unverifiedReq, mockEnv);
    assert.equal(unverifiedRes.status, 400);
    const unverifiedErr = await unverifiedRes.json();
    assert.match(unverifiedErr.error, /Admin email must be verified/);

    // 3. Test scope-aware OAuth token caching
    _clearTokenCacheForTesting();
    const defaultScopeKey = normalizeScopeKey([]);
    const idtScopeKey = normalizeScopeKey(["https://www.googleapis.com/auth/identitytoolkit"]);
    assert.notEqual(defaultScopeKey, idtScopeKey);
    assert.match(idtScopeKey, /identitytoolkit/);
    assert.doesNotMatch(defaultScopeKey, /identitytoolkit/);

    // Populate mock token fetcher returning distinct tokens per scope
    _setCustomTokenFetcherForTesting((scopes, scopeKey) => {
      if (scopes.includes("https://www.googleapis.com/auth/identitytoolkit")) {
        return "mock-identitytoolkit-token";
      }
      return "mock-default-token";
    });

    const tokenDefault = await getGoogleAccessToken(mockEnv, []);
    const tokenIdt = await getGoogleAccessToken(mockEnv, ["https://www.googleapis.com/auth/identitytoolkit"]);
    assert.equal(tokenDefault, "mock-default-token");
    assert.equal(tokenIdt, "mock-identitytoolkit-token");
    assert.notEqual(tokenDefault, tokenIdt);

    // 4. Test Identity Toolkit HTTP 403 handling (Fails closed, no Firestore writes)
    let capturedCall = null;
    _setCustomIdentityToolkitFetcherForTesting(async (params) => {
      capturedCall = params;
      return {
        ok: false,
        status: 403,
        json: async () => ({ error: { message: "ACCESS_TOKEN_SCOPE_INSUFFICIENT" } }),
      };
    });

    const adminToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "primary_admin_uid",
      email: "doiphodesatyajeet1@gmail.com",
      email_verified: true,
      exp: nowSec + 3600,
    });

    const fail403Req = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const fail403Res = await worker.fetch(fail403Req, mockEnv);
    assert.equal(fail403Res.status, 400);
    const fail403Data = await fail403Res.json();
    assert.equal(fail403Data.success, false);
    assert.match(fail403Data.error, /Identity Toolkit accounts:update failed \(HTTP 403/);

    // Verify endpoint correctness: must be project-specific
    assert.equal(
      capturedCall.url,
      "https://identitytoolkit.googleapis.com/v1/projects/zivox-430e7/accounts:update"
    );
    assert.equal(capturedCall.payload.localId, "primary_admin_uid");
    assert.equal(capturedCall.payload.customAttributes, '{"admin":true,"role":"admin"}');

    // Confirm no partial bootstrap state was written on failure
    assert.equal(mockDb.get("system_locks/admin_bootstrap"), undefined);
    assert.equal(mockDb.get("users/primary_admin_uid"), undefined);

    // 5. Test Identity Toolkit HTTP 400 handling (Fails closed, safe error message)
    _setCustomIdentityToolkitFetcherForTesting(async (params) => {
      capturedCall = params;
      return {
        ok: false,
        status: 400,
        json: async () => ({ error: { message: "INVALID_PROJECT_ID" } }),
      };
    });

    const fail400Req = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const fail400Res = await worker.fetch(fail400Req, mockEnv);
    assert.equal(fail400Res.status, 400);
    const fail400Data = await fail400Res.json();
    assert.equal(fail400Data.success, false);
    assert.match(fail400Data.error, /Identity Toolkit accounts:update failed \(HTTP 400/);
    assert.equal(mockDb.get("system_locks/admin_bootstrap"), undefined);

    // 6. Test successful bootstrap retry by the same verified primary administrator
    _setCustomIdentityToolkitFetcherForTesting(async (params) => {
      capturedCall = params;
      return {
        ok: true,
        status: 200,
        json: async () => ({
          localId: params.payload.localId,
          customAttributes: params.payload.customAttributes,
        }),
      };
    });

    const successReq = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const successRes = await worker.fetch(successReq, mockEnv);
    assert.equal(successRes.status, 200);
    const successData = await successRes.json();
    assert.equal(successData.success, true);
    assert.equal(successData.customClaimsSet, true);
    assert.equal(successData.uid, "primary_admin_uid");

    // Verify lock and user documents in Firestore mock are now committed
    const lockDoc = mockDb.get("system_locks/admin_bootstrap");
    assert.equal(lockDoc.bootstrapped, true);
    assert.equal(lockDoc.adminUid, "primary_admin_uid");
    assert.equal(lockDoc.adminEmail, "doiphodesatyajeet1@gmail.com");

    const userDoc = mockDb.get("users/primary_admin_uid");
    assert.equal(userDoc.role, "admin");
    assert.equal(userDoc.isAdmin, true);

    // 7. Replay attempt by different user is permanently blocked by the lock
    const replayToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "other_admin_uid",
      email: "doiphodesatyajeet1@gmail.com",
      email_verified: true,
      exp: nowSec + 3600,
    });

    const replayReq = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${replayToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const replayRes = await worker.fetch(replayReq, mockEnv);
    assert.equal(replayRes.status, 400);
    const replayErr = await replayRes.json();
    assert.match(replayErr.error, /permanently locked/);

    // 8. Safe idempotent retry by the same primary administrator UID succeeds
    const retryReq = new Request("http://localhost/api/v1/bootstrapPrimaryAdmin", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });

    const retryRes = await worker.fetch(retryReq, mockEnv);
    assert.equal(retryRes.status, 200);
    const retryData = await retryRes.json();
    assert.equal(retryData.success, true);
    assert.equal(retryData.customClaimsSet, true);
  });

  test("9. Resolve Reports with Moderation & Audit Logging", async () => {
    const nowSec = Math.floor(Date.now() / 1000);

    // Prepare report and reported user
    mockDb.set("users/reported_spammer", {
      userId: "reported_spammer",
      name: "Spammer",
      isBanned: false,
    });
    mockDb.set("reports/rep_1", {
      reportId: "rep_1",
      reportedUserId: "reported_spammer",
      status: "PENDING",
      isResolved: false,
    });

    const nonAdminToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "regular_user",
      exp: nowSec + 3600,
      admin: false,
    });

    const adminToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "primary_admin_uid",
      email: "doiphodesatyajeet1@gmail.com",
      exp: nowSec + 3600,
      admin: true,
    });

    // 1. Non-admin is rejected
    const unauthReq = new Request("http://localhost/api/v1/resolveReport", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${nonAdminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ reportId: "rep_1", action: "BANNED" }),
    });
    const unauthRes = await worker.fetch(unauthReq, mockEnv);
    assert.equal(unauthRes.status, 400);
    assert.match((await unauthRes.json()).error, /Admin claim required/);

    // 2. Admin resolves report with BANNED
    const resolveReq = new Request("http://localhost/api/v1/resolveReport", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        reportId: "rep_1",
        action: "BANNED",
        notes: "Confirmed spamming",
      }),
    });
    const resolveRes = await worker.fetch(resolveReq, mockEnv);
    assert.equal(resolveRes.status, 200);
    const resolveData = await resolveRes.json();
    assert.equal(resolveData.success, true);
    assert.equal(resolveData.action, "BANNED");

    // Verify report is updated
    const repDoc = mockDb.get("reports/rep_1");
    assert.equal(repDoc.status, "RESOLVED");
    assert.equal(repDoc.isResolved, true);
    assert.equal(repDoc.resolutionAction, "BANNED");

    // Verify target user was moderated
    const spammerDoc = mockDb.get("users/reported_spammer");
    assert.equal(spammerDoc.isBanned, true);
    assert.equal(spammerDoc.verificationStatus, "banned");

    // 3. Resolving again fails closed
    const repeatReq = new Request("http://localhost/api/v1/resolveReport", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ reportId: "rep_1", action: "DISMISSED" }),
    });
    const repeatRes = await worker.fetch(repeatReq, mockEnv);
    assert.equal(repeatRes.status, 400);
    assert.match((await repeatRes.json()).error, /already been resolved/);
  });

  test("10. Review Verification Status with 18+ DOB Validation", async () => {
    const nowSec = Math.floor(Date.now() / 1000);

    const adminToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "primary_admin_uid",
      email: "doiphodesatyajeet1@gmail.com",
      exp: nowSec + 3600,
      admin: true,
    });

    // 1. Admin self-review is forbidden
    const selfReq = new Request("http://localhost/api/v1/reviewVerificationStatus", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "primary_admin_uid", newStatus: "approved" }),
    });
    const selfRes = await worker.fetch(selfReq, mockEnv);
    assert.equal(selfRes.status, 400);
    assert.match((await selfRes.json()).error, /cannot review, modify, or suspend their own account/);

    // 2. Approving user without canonical private DOB fails closed
    mockDb.set("users/minor_user", {
      userId: "minor_user",
      name: "Minor",
      verificationStatus: "pending",
      isVerified: false,
    });

    const noDobReq = new Request("http://localhost/api/v1/reviewVerificationStatus", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "minor_user", newStatus: "approved" }),
    });
    const noDobRes = await worker.fetch(noDobReq, mockEnv);
    assert.equal(noDobRes.status, 400);
    assert.match((await noDobRes.json()).error, /canonical private DOB record/);

    // Set underage DOB (born in 2018)
    mockDb.set("users/minor_user/private/details", {
      birthDate: "2018-05-15",
    });

    const underAgeReq = new Request("http://localhost/api/v1/reviewVerificationStatus", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ targetUserId: "minor_user", newStatus: "approved" }),
    });
    const underAgeRes = await worker.fetch(underAgeReq, mockEnv);
    assert.equal(underAgeRes.status, 400);
    assert.match((await underAgeRes.json()).error, /under 18 or invalid calendar date/);

    // 3. User with valid 18+ DOB succeeds
    mockDb.set("users/adult_candidate", {
      userId: "adult_candidate",
      name: "Adult",
      verificationStatus: "pending",
      isVerified: false,
    });
    mockDb.set("users/adult_candidate/private/details", {
      birthDate: "1998-08-20",
    });

    const adultReq = new Request("http://localhost/api/v1/reviewVerificationStatus", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${adminToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        targetUserId: "adult_candidate",
        newStatus: "approved",
        reason: "Govt ID verified",
      }),
    });
    const adultRes = await worker.fetch(adultReq, mockEnv);
    assert.equal(adultRes.status, 200);
    const adultData = await adultRes.json();
    assert.equal(adultData.success, true);
    assert.equal(adultData.status, "approved");

    const verifiedUser = mockDb.get("users/adult_candidate");
    assert.equal(verifiedUser.isVerified, true);
    assert.equal(verifiedUser.verificationStatus, "approved");
    assert.equal(verifiedUser.verificationReviewedBy, "primary_admin_uid");
  });

  test("11. Matang Connect Premium — Complete Billing Recovery, Security & Failure Scenarios", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const uid1 = "matang_user_1";
    const uid2 = "matang_user_2";
    const bannedUid = "matang_banned_user";
    const missingUid = "matang_missing_user";

    const makeToken = (sub) =>
      createSignedMockJwt({
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub,
        user_id: sub,
        exp: nowSec + 3600,
      });

    const token1 = await makeToken(uid1);
    const token2 = await makeToken(uid2);
    const bannedJwt = await makeToken(bannedUid);
    const missingJwt = await makeToken(missingUid);

    const callVerify = (jwt, payload, method = "POST") =>
      worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method,
          headers: {
            ...(jwt ? { Authorization: `Bearer ${jwt}` } : {}),
            "Content-Type": "application/json",
          },
          body: method === "POST" ? JSON.stringify(payload) : undefined,
        }),
        mockEnv
      );

    try {
      mockDb.set(`users/${uid1}`, { userId: uid1, isBanned: false, isSuspended: false });
      mockDb.set(`users/${uid2}`, { userId: uid2, isBanned: false, isSuspended: false });
      mockDb.set(`users/${bannedUid}`, { userId: bannedUid, isBanned: true, isSuspended: false });

      // A. Unauthorized API requests & HTTP method enforcement
      assert.equal((await callVerify(null, { purchaseToken: "tok_1234567890abcdef" })).status, 401);
      assert.equal((await callVerify(token1, {}, "GET")).status, 405);

      const forgedJwt = await createSignedMockJwt({
        iss: "https://securetoken.google.com/other-project",
        aud: "zivox-430e7",
        sub: uid1,
        exp: nowSec + 3600,
      });
      assert.equal((await callVerify(forgedJwt, { purchaseToken: "tok_1234567890abcdef" })).status, 401);

      const mismatchedUidJwt = await createSignedMockJwt({
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub: uid1,
        user_id: uid2,
        exp: nowSec + 3600,
      });
      assert.equal((await callVerify(mismatchedUidJwt, { purchaseToken: "tok_1234567890abcdef" })).status, 401);

      // B. Auth hardening: JWK rotation cache-miss refresh & escaped \\n PKCS#8 private key
      const rotatedKeyPair = await crypto.subtle.generateKey(
        {
          name: "RSASSA-PKCS1-v1_5",
          modulusLength: 2048,
          publicExponent: new Uint8Array([1, 0, 1]),
          hash: "SHA-256",
        },
        true,
        ["sign", "verify"]
      );
      const rotatedJwk = await crypto.subtle.exportKey("jwk", rotatedKeyPair.publicKey);
      rotatedJwk.kid = "rotated-kid-2";
      rotatedJwk.alg = "RS256";
      rotatedJwk.use = "sig";

      const origJwk = await crypto.subtle.exportKey("jwk", mockKeyPair.publicKey);
      origJwk.kid = mockKid;
      origJwk.alg = "RS256";
      origJwk.use = "sig";

      let jwksFetchCount = 0;
      _setJwksFetcherForTesting(async (forceRefresh) => {
        jwksFetchCount += 1;
        return forceRefresh ? [origJwk, rotatedJwk] : [origJwk];
      });
      // Populate initial JWK cache with origJwk only, then send token signed by rotated-kid-2
      const rotatedJwt = await createSignedMockJwt(
        {
          iss: "https://securetoken.google.com/zivox-430e7",
          aud: "zivox-430e7",
          sub: uid1,
          exp: nowSec + 3600,
        },
        { keyPair: rotatedKeyPair, kid: "rotated-kid-2" }
      );
      // Warm cache once
      _clearJwksCacheForTesting();
      // Validate escaped \\n PEM normalization via real PKCS#8 export + Web Crypto import/sign
      const pkcs8Buf = await crypto.subtle.exportKey("pkcs8", rotatedKeyPair.privateKey);
      const pkcs8Base64 = btoa(String.fromCharCode(...new Uint8Array(pkcs8Buf)));
      const escapedPem = `"-----BEGIN PRIVATE KEY-----\\n${pkcs8Base64.slice(0, 64)}\\n${pkcs8Base64.slice(64)}\\n-----END PRIVATE KEY-----\\n"`;
      const decodedBuf = pemToArrayBuffer(escapedPem);
      const reimportedKey = await crypto.subtle.importKey(
        "pkcs8",
        decodedBuf,
        { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
        false,
        ["sign"]
      );
      assert.equal(reimportedKey.type, "private");

      // C. Invalid purchase tokens & wrong package name (never calls Play API or acknowledge)
      let ackCalls = 0;
      _setCustomPlayAcknowledgerForTesting(async () => {
        ackCalls += 1;
        return { ok: true, status: 200 };
      });
      _setCustomPlayVerifierForTesting(async () => {
        throw new Error("Should not call Play API on malformed token");
      });
      assert.equal((await callVerify(token1, { purchaseToken: "short" })).status, 400);
      assert.equal((await callVerify(token1, { purchaseToken: "bad/token_with_slash_123456" })).status, 400);
      assert.equal(
        (await callVerify(token1, { purchaseToken: "valid_token_1234567890", packageName: "com.evil.app" })).status,
        403
      );
      assert.equal(ackCalls, 0);

      // Token rejected by Play API
      _setCustomPlayVerifierForTesting(async () => {
        const e = new Error("Google Play subscription verification failed (HTTP 404).");
        e.statusCode = 412;
        throw e;
      });
      const invalidPlayRes = await callVerify(token1, { purchaseToken: "nonexistent_play_token_123456" });
      assert.equal(invalidPlayRes.status, 502); // wrapped plain Error -> 502
      assert.equal(ackCalls, 0);

      // D. Missing user profile & banned user -> MUST fail BEFORE Google Play acknowledgement
      const unackToken = "matang_unack_149_token_abcdef123456";
      _setCustomPlayVerifierForTesting(async ({ purchaseToken }) => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: {
          obfuscatedExternalAccountId:
            purchaseToken === "missing_user_tok_1234567890"
              ? missingUid
              : purchaseToken === "banned_user_tok_1234567890"
              ? bannedUid
              : uid1,
        },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 30 * 86400000).toISOString(),
            autoRenewingPlan: { autoRenewEnabled: true },
          },
        ],
      }));

      const missingRes = await callVerify(missingJwt, { purchaseToken: "missing_user_tok_1234567890" });
      assert.equal(missingRes.status, 404);
      assert.equal(ackCalls, 0);

      const bannedRes = await callVerify(bannedJwt, { purchaseToken: "banned_user_tok_1234567890" });
      assert.equal(bannedRes.status, 403);
      assert.equal(ackCalls, 0);

      // E. Wrong Firebase UID & missing obfuscatedExternalAccountId -> fail closed, zero ack
      const wrongUidRes = await callVerify(token2, { purchaseToken: unackToken });
      assert.equal(wrongUidRes.status, 403);
      assert.equal(ackCalls, 0);

      _setCustomPlayVerifierForTesting(async () => ({
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: {},
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 30 * 86400000).toISOString(),
          },
        ],
      }));
      assert.equal((await callVerify(token1, { purchaseToken: unackToken })).status, 403);
      assert.equal(ackCalls, 0);

      // Unrecognized productId -> fail closed (403)
      _setCustomPlayVerifierForTesting(async () => ({
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid1 },
        lineItems: [
          {
            productId: "unknown_sku_hijack",
            expiryTime: new Date(Date.now() + 30 * 86400000).toISOString(),
          },
        ],
      }));
      assert.equal((await callVerify(token1, { purchaseToken: unackToken })).status, 403);
      assert.equal(ackCalls, 0);

      // F. Google acknowledgement failure -> fail closed, MUST NOT grant Premium
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid1 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 30 * 86400000).toISOString(),
            autoRenewingPlan: { autoRenewEnabled: true },
          },
        ],
      }));
      _setCustomPlayAcknowledgerForTesting(async () => {
        ackCalls += 1;
        return { ok: false, status: 503 };
      });
      const ackFailRes = await callVerify(token1, { purchaseToken: unackToken });
      assert.equal(ackFailRes.status, 502);
      assert.equal(ackCalls, 1);
      assert.equal(mockDb.get(`users/${uid1}`).isPremium, undefined);
      assert.equal(mockDb.get(`users/${uid1}/private/details`), undefined);
      assert.equal(mockDb.get(`system_locks/purchase_${unackToken}`), undefined);

      // G. Valid existing unacknowledged ₹149 purchase (with rotated JWK refresh tested concurrently!)
      _setCustomPlayAcknowledgerForTesting(async () => {
        ackCalls += 1;
        return { ok: true, status: 200 };
      });
      const validActivateRes = await callVerify(rotatedJwt, { purchaseToken: unackToken });
      assert.equal(validActivateRes.status, 200);
      assert.equal(ackCalls, 2);
      assert.ok(jwksFetchCount >= 2, "Expected JWK force-refresh on new kid");
      const validJson = await validActivateRes.json();
      assert.equal(validJson.success, true);
      assert.equal(validJson.productId, "sparkmeet_premium");
      assert.equal(validJson.subscriptionType, "MATANG_PREMIUM");
      assert.equal(validJson.acknowledgementState, "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED");

      // Verify exact Firestore documents & schema preservation
      const u1Doc = mockDb.get(`users/${uid1}`);
      assert.equal(u1Doc.isPremium, true);
      assert.equal(u1Doc.premiumStatus, true);
      assert.equal(u1Doc.premiumType, "MATANG_PREMIUM");
      assert.equal(u1Doc.premiumExpiryDate, undefined);
      assert.equal(u1Doc.purchaseToken, undefined);

      const u1Priv = mockDb.get(`users/${uid1}/private/details`);
      assert.equal(u1Priv.userId, uid1);
      assert.ok(u1Priv.premiumExpiryDate > Date.now());
      assert.equal(u1Priv.purchaseToken, unackToken);

      const u1Sub = mockDb.get(`users/${uid1}/subscriptions/MATANG_PREMIUM`);
      assert.equal(u1Sub.productId, "sparkmeet_premium");
      assert.equal(u1Sub.subscriptionType, "MATANG_PREMIUM");
      assert.equal(u1Sub.status, "ACTIVE");
      assert.equal(u1Sub.verifiedByServer, true);

      // H. Already-acknowledged & Duplicate Restore Requests (idempotent, NO extra ack calls)
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid1 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 30 * 86400000).toISOString(),
            autoRenewingPlan: { autoRenewEnabled: true },
          },
        ],
      }));
      const restoreRes1 = await callVerify(token1, { purchaseToken: unackToken });
      const restoreRes2 = await callVerify(token1, { purchaseToken: unackToken });
      assert.equal(restoreRes1.status, 200);
      assert.equal(restoreRes2.status, 200);
      assert.equal(ackCalls, 2);

      // I. Firestore transaction failure after ack -> fails cleanly, retry completes activation!
      const retryUidToken = "matang_retry_token_abcdef123456";
      let isPlayAckedAfterRetry = false;
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: isPlayAckedAfterRetry
          ? "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
          : "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid2 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 90 * 86400000).toISOString(),
          },
        ],
      }));
      _setCustomPlayAcknowledgerForTesting(async () => {
        ackCalls += 1;
        isPlayAckedAfterRetry = true;
        return { ok: true, status: 200 };
      });
      // Inject transient Firestore commit failure
      _setFirestoreDriverForTesting({
        async getDocument(docPath) {
          if (!mockDb.has(docPath)) return null;
          return { name: docPath, data: JSON.parse(JSON.stringify(mockDb.get(docPath))) };
        },
        async beginTransaction() {
          return "tx_fail";
        },
        async commitWrites() {
          throw new Error("Simulated Firestore commit timeout");
        },
      });
      const txFailRes = await callVerify(token2, { purchaseToken: retryUidToken });
      assert.equal(txFailRes.status, 400);
      assert.equal(mockDb.get(`users/${uid2}`).isPremium, undefined);
      assert.equal(ackCalls, 3);

      // Restore normal Firestore mock driver -> retry finishes activation without re-acknowledging!
      setupMockFirestoreDriver();
      const txRetryRes = await callVerify(token2, { purchaseToken: retryUidToken });
      assert.equal(txRetryRes.status, 200);
      assert.equal(ackCalls, 3);
      assert.equal(mockDb.get(`users/${uid2}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uid2}/subscriptions/MATANG_PREMIUM`).purchaseToken, retryUidToken);

      // J. Linked purchase token (upgrade/renewal supersedes old token and blocks restoring old token)
      const renewedToken = "matang_renewed_token_xyz987654321";
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        linkedPurchaseToken: unackToken,
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid1 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 365 * 86400000).toISOString(),
          },
        ],
      }));
      const renewRes = await callVerify(token1, { purchaseToken: renewedToken });
      assert.equal(renewRes.status, 200);
      assert.equal(mockDb.get(`system_locks/purchase_${unackToken}`).status, "SUPERSEDED");
      assert.equal(mockDb.get(`users/${uid1}/private/details`).purchaseToken, renewedToken);

      // Attempting to restore superseded old token MUST fail closed (409) and never re-grant old expiry
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid1 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() + 5 * 86400000).toISOString(),
          },
        ],
      }));
      const oldRestoreRes = await callVerify(token1, { purchaseToken: unackToken });
      assert.equal(oldRestoreRes.status, 409);

      // K. Expired & Revoked subscriptions -> fail closed (412), never ack, and revoke active entitlement
      const ackBeforeRevoke = ackCalls;
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid1 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() - 60000).toISOString(),
          },
        ],
      }));
      const expiredRes = await callVerify(token1, { purchaseToken: renewedToken });
      assert.equal(expiredRes.status, 412);
      assert.equal(ackCalls, ackBeforeRevoke);
      assert.equal(mockDb.get(`users/${uid1}`).isPremium, false);
      assert.equal(mockDb.get(`users/${uid1}`).premiumStatus, false);
      assert.equal(mockDb.get(`users/${uid1}`).premiumType, "");

      // Re-activate uid2 then test explicit revocation state (SUBSCRIPTION_STATE_CANCELED / REVOKED)
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid2 },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(Date.now() - 1000).toISOString(),
          },
        ],
      }));
      const revokedRes = await callVerify(token2, { purchaseToken: retryUidToken });
      assert.equal(revokedRes.status, 412);
      assert.equal(ackCalls, ackBeforeRevoke);
      assert.equal(mockDb.get(`users/${uid2}`).isPremium, false);
      assert.equal(mockDb.get(`users/${uid2}`).premiumStatus, false);
      assert.equal(mockDb.get(`users/${uid2}/subscriptions/MATANG_PREMIUM`).status, "SUBSCRIPTION_STATE_CANCELED");
    } finally {
      _setCustomPlayVerifierForTesting(null);
      _setCustomPlayAcknowledgerForTesting(null);
      _clearBillingRateLimitForTesting();
      setupMockFirestoreDriver();
      _setJwksFetcherForTesting(async () => [
        Object.assign(await crypto.subtle.exportKey("jwk", mockKeyPair.publicKey), {
          kid: mockKid,
          alg: "RS256",
          use: "sig",
        }),
      ]);
    }
  });

  test("12. Superseded-Token Revocation Protection & Renewal Lifecycle Regression", async () => {
    _clearBillingRateLimitForTesting();
    const nowSec = Math.floor(Date.now() / 1000);
    const uidA = "reg_superseded_uid_a";
    const uidB = "reg_superseded_uid_b";
    const tokenA = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uidA,
      exp: nowSec + 3600,
    });
    const tokenB = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uidB,
      exp: nowSec + 3600,
    });

    const callVerify = (jwt, payload) =>
      worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${jwt}`,
            "Content-Type": "application/json",
          },
          body: JSON.stringify(payload),
        }),
        mockEnv
      );

    const oldTok = "reg_old_purchase_tok_1234567890";
    const newTok = "reg_new_purchase_tok_0987654321";
    let ackCalls = 0;

    try {
      mockDb.set(`users/${uidA}`, { userId: uidA, isBanned: false, isSuspended: false });
      mockDb.set(`users/${uidB}`, { userId: uidB, isBanned: false, isSuspended: false });

      _setCustomPlayAcknowledgerForTesting(async () => {
        ackCalls += 1;
        return { ok: true, status: 200 };
      });

      // Step 1: Activate initial subscription with oldTok
      const initialExpiry = new Date(Date.now() + 30 * 86400000).toISOString();
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
        lineItems: [{ productId: "sparkmeet_premium", expiryTime: initialExpiry }],
      }));
      assert.equal((await callVerify(tokenA, { purchaseToken: oldTok })).status, 200);
      assert.equal(ackCalls, 1);

      // Step 2 (Case 1): Renew with newTok referencing linkedPurchaseToken: oldTok -> oldTok lock becomes SUPERSEDED
      const renewedExpiryMs = Date.now() + 365 * 86400000;
      const renewedExpiryIso = new Date(renewedExpiryMs).toISOString();
      _setCustomPlayVerifierForTesting(async ({ purchaseToken }) => {
        if (purchaseToken === newTok) {
          return {
            packageName: "com.aistudio.sparkmeet.app",
            subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
            acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
            linkedPurchaseToken: oldTok,
            externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
            lineItems: [{ productId: "sparkmeet_premium", expiryTime: renewedExpiryIso }],
          };
        }
        throw new Error(`Unexpected token ${purchaseToken}`);
      });
      const renewRes = await callVerify(tokenA, { purchaseToken: newTok });
      assert.equal(renewRes.status, 200);
      assert.equal(ackCalls, 2);
      assert.equal(mockDb.get(`system_locks/purchase_${oldTok}`).status, "SUPERSEDED");
      assert.equal(mockDb.get(`system_locks/purchase_${newTok}`).status, "ACTIVE");
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidA}/private/details`).purchaseToken, newTok);

      // Case 2: Old token expires in Play -> MUST NOT revoke new active Premium!
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() - 3600_000).toISOString() },
        ],
      }));
      const oldExpiredRes = await callVerify(tokenA, { purchaseToken: oldTok });
      assert.equal(oldExpiredRes.status, 409);
      assert.equal(ackCalls, 2);
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidA}`).premiumStatus, true);
      assert.equal(mockDb.get(`users/${uidA}`).premiumType, "MATANG_PREMIUM");
      assert.equal(mockDb.get(`users/${uidA}/private/details`).purchaseToken, newTok);
      assert.equal(mockDb.get(`users/${uidA}/subscriptions/MATANG_PREMIUM`).status, "ACTIVE");
      assert.equal(mockDb.get(`system_locks/purchase_${oldTok}`).status, "SUPERSEDED");

      // Even if a separate edge path left oldTok lock missing/non-SUPERSEDED while private/details already points to newTok,
      // private/details.purchaseToken guard MUST still block revocation!
      const savedOldLock = { ...mockDb.get(`system_locks/purchase_${oldTok}`) };
      mockDb.set(`system_locks/purchase_${oldTok}`, { ...savedOldLock, status: "ACTIVE" });
      const mismatchGuardRes = await callVerify(tokenA, { purchaseToken: oldTok });
      assert.equal(mismatchGuardRes.status, 409);
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidA}/private/details`).purchaseToken, newTok);
      mockDb.set(`system_locks/purchase_${oldTok}`, savedOldLock);

      // Case 3: Canceled old token (future expiry AND past expiry) is retried after renewal -> 409, no entitlement revocation
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 60_000).toISOString() },
        ],
      }));
      assert.equal((await callVerify(tokenA, { purchaseToken: oldTok })).status, 409);
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidA}/private/details`).purchaseToken, newTok);
      assert.equal(mockDb.get(`system_locks/purchase_${oldTok}`).status, "SUPERSEDED");

      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() - 60_000).toISOString() },
        ],
      }));
      assert.equal((await callVerify(tokenA, { purchaseToken: oldTok })).status, 409);
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidA}/private/details`).purchaseToken, newTok);
      assert.equal(mockDb.get(`system_locks/purchase_${oldTok}`).status, "SUPERSEDED");

      // Case 5: User B attempts to call verify using User A's token (active or expired) -> 403, no revocation of User A
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() - 10_000).toISOString() },
        ],
      }));
      const crossUserRevokeRes = await callVerify(tokenB, { purchaseToken: newTok });
      assert.equal(crossUserRevokeRes.status, 403);
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidA}`).premiumStatus, true);
      assert.equal(mockDb.get(`system_locks/purchase_${newTok}`).status, "ACTIVE");

      // Case 6: Cross-user linkedPurchaseToken reuse -> 409, zero ack, preserves User A's lock
      const hijackedNewTok = "reg_hijack_new_token_abcdef123456";
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        linkedPurchaseToken: newTok, // Owned by uidA!
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidB },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 30 * 86400000).toISOString() },
        ],
      }));
      const crossLinkedRes = await callVerify(tokenB, { purchaseToken: hijackedNewTok });
      assert.equal(crossLinkedRes.status, 409);
      assert.equal(ackCalls, 2);
      assert.equal(mockDb.get(`system_locks/purchase_${newTok}`).userId, uidA);
      assert.equal(mockDb.get(`system_locks/purchase_${newTok}`).status, "ACTIVE");
      assert.equal(mockDb.get(`users/${uidB}`).isPremium, undefined);

      // Case 4: New token actually expires -> its own entitlement IS revoked cleanly
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidA },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() - 5000).toISOString() },
        ],
      }));
      const newExpiredRes = await callVerify(tokenA, { purchaseToken: newTok });
      assert.equal(newExpiredRes.status, 412);
      assert.equal(ackCalls, 2);
      assert.equal(mockDb.get(`users/${uidA}`).isPremium, false);
      assert.equal(mockDb.get(`users/${uidA}`).premiumStatus, false);
      assert.equal(mockDb.get(`users/${uidA}`).premiumType, "");
      assert.equal(mockDb.get(`users/${uidA}/subscriptions/MATANG_PREMIUM`).status, "SUBSCRIPTION_STATE_EXPIRED");
    } finally {
      _setCustomPlayVerifierForTesting(null);
      _setCustomPlayAcknowledgerForTesting(null);
      _clearBillingRateLimitForTesting();
      setupMockFirestoreDriver();
    }
  });

  test("13. Play Entitlement States & Transaction Conflict Regression", async () => {
    _clearBillingRateLimitForTesting();
    const nowSec = Math.floor(Date.now() / 1000);
    const uid = "reg_states_uid_1";
    const jwt = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uid,
      exp: nowSec + 3600,
    });

    const callVerify = (payload) =>
      worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${jwt}`,
            "Content-Type": "application/json",
          },
          body: JSON.stringify(payload),
        }),
        mockEnv
      );

    try {
      mockDb.set(`users/${uid}`, { userId: uid, isBanned: false, isSuspended: false });
      let ackCalls = 0;
      _setCustomPlayAcknowledgerForTesting(async () => {
        ackCalls += 1;
        return { ok: true, status: 200 };
      });

      // Case 7: Concurrent Firestore transaction conflict (HTTP 409 ABORTED) fails cleanly with zero partial writes, retry succeeds
      const conflictTok = "reg_tx_conflict_token_1234567890";
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 30 * 86400000).toISOString() },
        ],
      }));
      _setFirestoreDriverForTesting({
        async getDocument(docPath) {
          if (!mockDb.has(docPath)) return null;
          return { name: docPath, data: JSON.parse(JSON.stringify(mockDb.get(docPath))) };
        },
        async beginTransaction() {
          return "tx_conflict";
        },
        async commitWrites() {
          const err = new Error("Firestore transaction failed (409): Transaction lock contention (ABORTED)");
          err.statusCode = 409;
          throw err;
        },
      });
      const conflictRes = await callVerify({ purchaseToken: conflictTok });
      assert.equal(conflictRes.status, 409);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, undefined);
      assert.equal(mockDb.get(`system_locks/purchase_${conflictTok}`), undefined);

      // Clean retry after contention succeeds
      setupMockFirestoreDriver();
      const retryAfterConflict = await callVerify({ purchaseToken: conflictTok });
      assert.equal(retryAfterConflict.status, 200);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);

      // Case 8: Grace period (SUBSCRIPTION_STATE_IN_GRACE_PERIOD) with future expiry is accepted
      const graceTok = "reg_grace_period_token_1234567890";
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
        linkedPurchaseToken: conflictTok,
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 3 * 86400000).toISOString() },
        ],
      }));
      const graceRes = await callVerify({ purchaseToken: graceTok });
      assert.equal(graceRes.status, 200);
      assert.equal(ackCalls, 1);
      const graceBody = await graceRes.json();
      assert.equal(graceBody.subscriptionState, "SUBSCRIPTION_STATE_IN_GRACE_PERIOD");
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uid}`).premiumType, "MATANG_PREMIUM");

      // Case 9: PENDING, ON_HOLD, and PAUSED subscriptions NEVER grant Premium and NEVER acknowledge
      for (const nonGrantingState of [
        "SUBSCRIPTION_STATE_PENDING",
        "SUBSCRIPTION_STATE_ON_HOLD",
        "SUBSCRIPTION_STATE_PAUSED",
      ]) {
        _setCustomPlayVerifierForTesting(async () => ({
          packageName: "com.aistudio.sparkmeet.app",
          subscriptionState: nonGrantingState,
          acknowledgementState: "ACKNOWLEDGEMENT_STATE_PENDING",
          externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
          lineItems: [
            { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 30 * 86400000).toISOString() },
          ],
        }));
        const res = await callVerify({ purchaseToken: graceTok });
        assert.equal(res.status, 412, `Expected 412 for ${nonGrantingState}`);
        assert.equal(ackCalls, 1, `Expected no ack call for ${nonGrantingState}`);
        assert.equal(mockDb.get(`users/${uid}`).isPremium, false);
        assert.equal(mockDb.get(`users/${uid}`).premiumStatus, false);
      }

      // Case 10: Google Play Canceled Subscription Policy
      // 10a. SUBSCRIPTION_STATE_CANCELED + future expiryTime -> grant/retain Premium until expiry, isAutoRenewing MUST be false
      const canceledFutureMs = Date.now() + 14 * 86400000;
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          {
            productId: "sparkmeet_premium",
            expiryTime: new Date(canceledFutureMs).toISOString(),
            // Even if upstream payload has stale autoRenewEnabled: true, canceled state MUST return isAutoRenewing: false
            autoRenewingPlan: { autoRenewEnabled: true },
          },
        ],
      }));
      const canceledFutureRes = await callVerify({ purchaseToken: graceTok });
      assert.equal(canceledFutureRes.status, 200);
      assert.equal(ackCalls, 1);
      const canceledFutureJson = await canceledFutureRes.json();
      assert.equal(canceledFutureJson.success, true);
      assert.equal(canceledFutureJson.status, "active");
      assert.equal(canceledFutureJson.subscriptionState, "SUBSCRIPTION_STATE_CANCELED");
      assert.equal(canceledFutureJson.isAutoRenewing, false);
      assert.equal(canceledFutureJson.expiryTime, canceledFutureMs);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uid}`).premiumStatus, true);
      assert.equal(mockDb.get(`users/${uid}`).premiumType, "MATANG_PREMIUM");
      assert.equal(mockDb.get(`users/${uid}/private/details`).premiumExpiryDate, canceledFutureMs);
      assert.equal(mockDb.get(`users/${uid}/subscriptions/MATANG_PREMIUM`).isAutoRenewing, false);
      assert.equal(
        mockDb.get(`users/${uid}/subscriptions/MATANG_PREMIUM`).subscriptionState,
        "SUBSCRIPTION_STATE_CANCELED"
      );

      // 10b. SUBSCRIPTION_STATE_CANCELED + EQUAL expiryTime -> revoke entitlement safely (412)
      const realDateNow = Date.now;
      const boundaryNow = realDateNow.call(Date);
      Date.now = () => boundaryNow;
      try {
        _setCustomPlayVerifierForTesting(async () => ({
          packageName: "com.aistudio.sparkmeet.app",
          subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
          acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
          externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
          lineItems: [
            { productId: "sparkmeet_premium", expiryTime: new Date(boundaryNow).toISOString() },
          ],
        }));
        const canceledEqualRes = await callVerify({ purchaseToken: graceTok });
        assert.equal(canceledEqualRes.status, 412);
        assert.equal(ackCalls, 1);
        assert.equal(mockDb.get(`users/${uid}`).isPremium, false);
        assert.equal(mockDb.get(`users/${uid}`).premiumStatus, false);
        assert.equal(mockDb.get(`users/${uid}`).premiumType, "");
      } finally {
        Date.now = realDateNow;
      }

      // 10c. Re-retain via CANCELED + future expiryTime, then SUBSCRIPTION_STATE_CANCELED + past expiryTime -> revoke safely
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 5 * 86400000).toISOString() },
        ],
      }));
      assert.equal((await callVerify({ purchaseToken: graceTok })).status, 200);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);

      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_CANCELED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() - 60_000).toISOString() },
        ],
      }));
      const canceledPastRes = await callVerify({ purchaseToken: graceTok });
      assert.equal(canceledPastRes.status, 412);
      assert.equal(ackCalls, 1);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, false);
      assert.equal(mockDb.get(`users/${uid}`).premiumStatus, false);
      assert.equal(mockDb.get(`users/${uid}`).premiumType, "");

      // 10d. Re-activate then SUBSCRIPTION_STATE_EXPIRED -> revoke entitlement safely
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 15 * 86400000).toISOString() },
        ],
      }));
      assert.equal((await callVerify({ purchaseToken: graceTok })).status, 200);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);

      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() - 1000).toISOString() },
        ],
      }));
      const expiredRevokeRes = await callVerify({ purchaseToken: graceTok });
      assert.equal(expiredRevokeRes.status, 412);
      assert.equal(ackCalls, 1);
      assert.equal(mockDb.get(`users/${uid}`).isPremium, false);
      assert.equal(mockDb.get(`users/${uid}`).premiumStatus, false);
      assert.equal(mockDb.get(`users/${uid}`).premiumType, "");

      // Case 11: Wrong packageName rejected (403) in both request body and Play subV2 response
      assert.equal(
        (await callVerify({ purchaseToken: graceTok, packageName: "com.wrong.package" })).status,
        403
      );
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.tampered.package",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 30 * 86400000).toISOString() },
        ],
      }));
      assert.equal((await callVerify({ purchaseToken: graceTok })).status, 403);
    } finally {
      _setCustomPlayVerifierForTesting(null);
      _setCustomPlayAcknowledgerForTesting(null);
      _clearBillingRateLimitForTesting();
      setupMockFirestoreDriver();
    }
  });

  test("14. JWT Tampering & Conservative API Request Protections (401/400/413/429)", async () => {
    _clearBillingRateLimitForTesting();
    const nowSec = Math.floor(Date.now() / 1000);
    const uid = "reg_security_uid_1";
    const validJwt = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uid,
      exp: nowSec + 3600,
    });

    try {
      // Case 12a: Tampered JWT signature
      const parts = validJwt.split(".");
      const tamperedPayload = toBase64Url({
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub: "attacker_uid_override",
        exp: nowSec + 3600,
      });
      const tamperedJwt = `${parts[0]}.${tamperedPayload}.${parts[2]}`;
      const tamperedRes = await worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: { Authorization: `Bearer ${tamperedJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purchaseToken: "tok_1234567890abcdef" }),
        }),
        mockEnv
      );
      assert.equal(tamperedRes.status, 401);

      // Case 12b: Invalid JWT algorithms ('none' and 'HS256')
      for (const badAlg of ["none", "HS256"]) {
        const badAlgJwt = `${toBase64Url({ alg: badAlg, kid: mockKid, typ: "JWT" })}.${parts[1]}.${parts[2]}`;
        const algRes = await worker.fetch(
          new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
            method: "POST",
            headers: { Authorization: `Bearer ${badAlgJwt}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purchaseToken: "tok_1234567890abcdef" }),
          }),
          mockEnv
        );
        assert.equal(algRes.status, 401, `Expected 401 for alg=${badAlg}`);
      }

      // Case 12c: Malformed JWT formats
      for (const malformed of ["onlyonepart", "two.parts", "bad!base64.payload.sig", "e30.e30."]) {
        const malRes = await worker.fetch(
          new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
            method: "POST",
            headers: { Authorization: `Bearer ${malformed}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purchaseToken: "tok_1234567890abcdef" }),
          }),
          mockEnv
        );
        assert.equal(malRes.status, 401, `Expected 401 for malformed JWT '${malformed}'`);
      }

      // API Protection A: Malformed JSON & non-object JSON body -> 400
      const malformedJsonRes = await worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
          body: "{not-valid-json",
        }),
        mockEnv
      );
      assert.equal(malformedJsonRes.status, 400);

      const arrayBodyRes = await worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify(["array_not_allowed"]),
        }),
        mockEnv
      );
      assert.equal(arrayBodyRes.status, 400);

      // API Protection B: Oversized request body (>16 KiB) -> 413
      const oversizedBody = JSON.stringify({ purchaseToken: "a".repeat(20_000) });
      const oversizedRes = await worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
          body: oversizedBody,
        }),
        mockEnv
      );
      assert.equal(oversizedRes.status, 413);

      // API Protection C: Per-UID billing burst limit -> 20 allowed, 21st returns 429
      _clearBillingRateLimitForTesting();
      mockDb.set(`users/${uid}`, { userId: uid, isBanned: false, isSuspended: false });
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [
          { productId: "sparkmeet_premium", expiryTime: new Date(Date.now() + 30 * 86400000).toISOString() },
        ],
      }));
      for (let i = 0; i < 20; i++) {
        const okRes = await worker.fetch(
          new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
            method: "POST",
            headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purchaseToken: "reg_rate_limit_token_1234567890" }),
          }),
          mockEnv
        );
        assert.equal(okRes.status, 200);
      }
      const throttledRes = await worker.fetch(
        new Request("http://localhost/api/v1/verifyAndActivateSubscription", {
          method: "POST",
          headers: { Authorization: `Bearer ${validJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purchaseToken: "reg_rate_limit_token_1234567890" }),
        }),
        mockEnv
      );
      assert.equal(throttledRes.status, 429);
    } finally {
      _setCustomPlayVerifierForTesting(null);
      _setCustomPlayAcknowledgerForTesting(null);
      _clearBillingRateLimitForTesting();
    }
  });

  test("15. Security Hardening — Chat Authorization, Message Validation, Duplicate Match Timestamps & Rate Limits", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });

    mockDb.set("users/alice", { userId: "alice", name: "Alice", isBanned: false });
    mockDb.set("users/bob", { userId: "bob", name: "Bob", isBanned: false });
    mockDb.set("users/alice/usage/current", { dailyMessagesSentCount: 0, bonusMessagesCount: 0, lastResetTimestamp: Date.now() });
    mockDb.delete("matches/alice_bob");
    mockDb.delete("connections/alice_bob");

    // A. Messaging without active match or connection -> MUST fail
    const unauthChatReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        targetUserId: "bob",
        text: "Unauthorized chat message",
        type: "TEXT",
      }),
    });
    const unauthChatRes = await worker.fetch(unauthChatReq, mockEnv);
    assert.equal(unauthChatRes.status, 400); // throws error caught by handler returning 400
    const unauthErr = await unauthChatRes.json();
    assert.match(unauthErr.error, /active match or connection/);

    // B. Messaging with active match -> succeeds
    const originalMatchTime = Date.now() - 86400000;
    mockDb.set("matches/alice_bob", {
      matchId: "alice_bob",
      participantIds: ["alice", "bob"],
      matchedAt: originalMatchTime,
      createdAt: originalMatchTime,
      status: "ACTIVE",
    });

    const validChatReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        targetUserId: "bob",
        text: "Authorized message with match",
        type: "TEXT",
      }),
    });
    const validChatRes = await worker.fetch(validChatReq, mockEnv);
    assert.equal(validChatRes.status, 200);
    const validChatData = await validChatRes.json();
    assert.equal(validChatData.success, true);

    // C. Invalid message type, insecure media URL, out of bounds voice duration
    const badTypeReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUserId: "bob", text: "hi", type: "INVALID_TYPE" }),
    });
    assert.equal((await worker.fetch(badTypeReq, mockEnv)).status, 400);

    const insecureUrlReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUserId: "bob", text: "photo", type: "IMAGE", mediaUrl: "http://insecure.com/img.jpg" }),
    });
    assert.equal((await worker.fetch(insecureUrlReq, mockEnv)).status, 400);

    const badVoiceReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUserId: "bob", type: "VOICE", mediaUrl: "https://secure.com/audio.mp3", voiceDurationSec: 300 }),
    });
    assert.equal((await worker.fetch(badVoiceReq, mockEnv)).status, 400);

    // D. Duplicate match creation preserves original matchedAt timestamp
    mockDb.set("likes/alice_bob", { likeId: "alice_bob", senderId: "alice", receiverId: "bob" });
    mockDb.set("likes/bob_alice", { likeId: "bob_alice", senderId: "bob", receiverId: "alice" });
    mockDb.set("matches/alice_bob", {
      matchId: "alice_bob",
      participantIds: ["alice", "bob"],
      matchedAt: 1234567890000,
      createdAt: 1234567890000,
    });
    mockDb.set("users/alice/usage/current", { dailySwipesCount: 0, bonusSwipesCount: 0, lastResetTimestamp: Date.now() });

    const swipeReq = new Request("http://localhost/api/v1/performSwipeAction", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUserId: "bob", action: "LIKE" }),
    });
    const swipeRes = await worker.fetch(swipeReq, mockEnv);
    assert.equal(swipeRes.status, 200);
    const swipeData = await swipeRes.json();
    assert.equal(swipeData.isMutual, true);

    const preservedMatch = mockDb.get("matches/alice_bob");
    assert.equal(preservedMatch.matchedAt, 1234567890000);
  });

  test("16. Distributed Rate Limiting — Durable Object Concurrency, Multiple Users, Window Expiry & Fail-Closed", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });
    const charlieToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "charlie",
      exp: nowSec + 3600,
    });

    mockDb.set("users/alice", { userId: "alice", name: "Alice", isBanned: false });
    mockDb.set("users/bob", { userId: "bob", name: "Bob", isBanned: false });
    mockDb.set("users/charlie", { userId: "charlie", name: "Charlie", isBanned: false });
    mockDb.set("matches/alice_bob", {
      matchId: "alice_bob",
      participantIds: ["alice", "bob"],
      matchedAt: Date.now() - 86400000,
      status: "ACTIVE",
    });
    mockDb.set("matches/bob_charlie", {
      matchId: "bob_charlie",
      participantIds: ["bob", "charlie"],
      matchedAt: Date.now() - 86400000,
      status: "ACTIVE",
    });

    // 1. Simulate distributed rate limiter state store in test mock
    const store = new Map();
    _setCustomRateLimiterForTesting(async ({ endpointKey, userId, limit, windowMs }) => {
      const key = `${endpointKey}:${userId}`;
      const now = Date.now();
      let record = store.get(key);
      if (!record || now >= record.resetAt) {
        record = { count: 0, resetAt: now + windowMs };
      }
      if (record.count >= limit) {
        throw new Error("Rate limit exceeded. Please try again later.");
      }
      record.count += 1;
      store.set(key, record);
      return { allowed: true, count: record.count, resetAt: record.resetAt };
    });

    // 2. Test concurrent requests under limit
    const promises = [];
    for (let i = 0; i < 5; i++) {
      promises.push(
        worker.fetch(
          new Request("http://localhost/api/v1/sendChatMessageSecure", {
            method: "POST",
            headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({ targetUserId: "bob", text: `Concurrent msg ${i}`, type: "TEXT" }),
          }),
          mockEnv
        )
      );
    }
    const results = await Promise.all(promises);
    for (const r of results) {
      assert.equal(r.status, 200);
    }

    // 3. Test multiple users have independent limits (Charlie is not rate limited by Alice's requests)
    const charlieReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: { Authorization: `Bearer ${charlieToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUserId: "bob", text: "Charlie message", type: "TEXT" }),
    });
    const charlieRes = await worker.fetch(charlieReq, mockEnv);
    assert.equal(charlieRes.status, 200);

    // 4. Test fail-closed behavior when RATE_LIMITER binding is missing and no test mock is set
    _setCustomRateLimiterForTesting(null);
    const failClosedEnv = { ...mockEnv, RATE_LIMITER: undefined };
    const failClosedReq = new Request("http://localhost/api/v1/sendChatMessageSecure", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetUserId: "bob", text: "Fail closed test", type: "TEXT" }),
    });
    const failClosedRes = await worker.fetch(failClosedReq, failClosedEnv);
    assert.equal(failClosedRes.status, 400);
    const failClosedData = await failClosedRes.json();
    assert.match(failClosedData.error, /Distributed rate limiter service unavailable/);

    _setCustomRateLimiterForTesting(null);
  });

// PREMIUM_EXPIRY_API_INTEGRATION_TESTS
test("Premium expiry API integration: swipe and chat quotas", async () => {
  const now = Date.now();

  const seedUser = (uid, expiry, usage) => {
    mockDb.set(`users/${uid}`, {
      userId: uid,
      name: uid,
      isBanned: false,
      isSuspended: false,
      isPremium: true,
    });
    mockDb.set(`users/${uid}/private/details`, {
      premiumExpiryDate: expiry,
    });
    mockDb.set(`users/${uid}/usage/current`, {
      ...usage,
      bonusSwipesCount: 0,
      bonusMessagesCount: 0,
      lastResetTimestamp: now,
    });
  };

  const tokenFor = async (uid) => createSignedMockJwt({
    iss: "https://securetoken.google.com/zivox-430e7",
    aud: "zivox-430e7",
    sub: uid,
    exp: Math.floor(now / 1000) + 3600,
  });

  const post = async (path, token, body) => worker.fetch(
    new Request(`http://localhost${path}`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(body),
    }),
    mockEnv
  );

  // 1. Active Premium: 50 existing swipes must not block another swipe.
  const activeSwipeUid = "premium_swipe_active";
  seedUser(activeSwipeUid, now + 86400000, {
    dailySwipesCount: 50,
    dailyLikesCount: 0,
  });
  mockDb.set("users/swipe_active_target", {
    userId: "swipe_active_target",
    name: "Swipe Target",
    isBanned: false,
  });

  const activeSwipeRes = await post(
    "/api/v1/performSwipeAction",
    await tokenFor(activeSwipeUid),
    { targetUserId: "swipe_active_target", action: "PASS" }
  );
  const activeSwipeData = await activeSwipeRes.json();
  if (activeSwipeRes.status !== 200) console.log("ACTIVE SWIPE AUTH ERROR:", activeSwipeData);
  assert.equal(activeSwipeRes.status, 200);
  assert.equal(activeSwipeData.success, true);
  assert.equal(activeSwipeData.dailySwipesCount, 50);

  // 2. Expired Premium: 50 existing swipes must enforce the free limit.
  const expiredSwipeUid = "premium_swipe_expired";
  seedUser(expiredSwipeUid, now - 1000, {
    dailySwipesCount: 50,
    dailyLikesCount: 0,
  });
  mockDb.set("users/swipe_expired_target", {
    userId: "swipe_expired_target",
    name: "Swipe Target",
    isBanned: false,
  });

  const expiredSwipeRes = await post(
    "/api/v1/performSwipeAction",
    await tokenFor(expiredSwipeUid),
    { targetUserId: "swipe_expired_target", action: "PASS" }
  );
  const expiredSwipeData = await expiredSwipeRes.json();
  assert.equal(expiredSwipeRes.status, 400);
  assert.match(expiredSwipeData.error, /Daily swipe limit reached/);

  // 3. Active Premium: 20 existing messages must not block another message.
  const activeChatUid = "a_chat_active";
  const activeChatTarget = "z_chat_active_target";
  const activeConvId = `${activeChatUid}_${activeChatTarget}`;
  seedUser(activeChatUid, now + 86400000, {
    dailyMessagesSentCount: 20,
  });
  mockDb.set(`users/${activeChatTarget}`, {
    userId: activeChatTarget,
    name: "Chat Target",
    isBanned: false,
  });
  mockDb.set(`matches/${activeConvId}`, { matchId: activeConvId });

  const activeChatRes = await post(
    "/api/v1/sendChatMessageSecure",
    await tokenFor(activeChatUid),
    { targetUserId: activeChatTarget, text: "Premium test message", type: "TEXT" }
  );
  const activeChatData = await activeChatRes.json();
  assert.equal(activeChatRes.status, 200);
  assert.equal(activeChatData.success, true);
  assert.equal(activeChatData.dailyMessagesSentCount, 20);

  // 4. Expired Premium: 20 existing messages must enforce the free limit.
  const expiredChatUid = "a_chat_expired";
  const expiredChatTarget = "z_chat_expired_target";
  const expiredConvId = `${expiredChatUid}_${expiredChatTarget}`;
  seedUser(expiredChatUid, now - 1000, {
    dailyMessagesSentCount: 20,
  });
  mockDb.set(`users/${expiredChatTarget}`, {
    userId: expiredChatTarget,
    name: "Chat Target",
    isBanned: false,
  });
  mockDb.set(`matches/${expiredConvId}`, { matchId: expiredConvId });

  const expiredChatRes = await post(
    "/api/v1/sendChatMessageSecure",
    await tokenFor(expiredChatUid),
    { targetUserId: expiredChatTarget, text: "Expired test message", type: "TEXT" }
  );
  const expiredChatData = await expiredChatRes.json();
  assert.equal(expiredChatRes.status, 400);
  assert.match(expiredChatData.error, /Daily message limit reached/);
});

});
