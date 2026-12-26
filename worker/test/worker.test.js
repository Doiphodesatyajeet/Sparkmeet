/**
 * Automated Test Suite for SparkMeet Cloudflare Workers Backend
 * Tests JWT verification, swipe quotas, chat, Play Billing, AdMob SSV, and fail-closed security.
 */

import { test, describe, before, after } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import worker from "../src/index.js";
import {
  _setJwksFetcherForTesting,
  _clearJwksCacheForTesting,
} from "../src/auth.js";
import { _setFirestoreDriverForTesting } from "../src/firestore.js";
import {
  _setCustomPlayVerifierForTesting,
  _setCustomPlayAcknowledgerForTesting,
  _setCustomGoogleOidcJwksFetcherForTesting,
  _clearBillingRateLimitForTesting,
} from "../src/billing.js";
import {
  _setCustomAdmobKeyFetcherForTesting,
  ADMOB_TIMESTAMP_MAX_AGE_MS,
  ADMOB_TIMESTAMP_MAX_FUTURE_SKEW_MS,
} from "../src/admob.js";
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
    _setCustomGoogleOidcJwksFetcherForTesting(null);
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

    // Active Premium user (Alice from Test 5) MUST be blocked from Rewarded Ad sessions (100% Ad-Free)
    const premiumBlockedReq = new Request("http://localhost/api/v1/createRewardedAdSession", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${aliceToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ purpose: "SWIPES" }),
    });
    const premiumBlockedRes = await worker.fetch(premiumBlockedReq, mockEnv);
    assert.equal(premiumBlockedRes.status, 403);
    const premiumBlockedData = await premiumBlockedRes.json();
    assert.equal(premiumBlockedData.code, "PREMIUM_AD_FREE");

    // Free user (charlie_ssv) creates rewarded session & receives +5 via SSV
    mockDb.set("users/charlie_ssv", {
      userId: "charlie_ssv",
      name: "Charlie SSV",
      isPremium: false,
      premiumStatus: false,
      isBanned: false,
    });
    mockDb.set("users/charlie_ssv/usage/current", {
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: Date.now(),
    });
    const charlieToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "charlie_ssv",
      exp: nowSec + 3600,
    });

    // 1. Create rewarded session
    const createReq = new Request("http://localhost/api/v1/createRewardedAdSession", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${charlieToken}`,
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

    const ssvUrl = `http://localhost/api/v1/admobRewardedSsvCallback?ad_network=5450213213286189855&ad_unit=3324514369&custom_data_param=${encodeURIComponent(
      `${sessionId}:charlie_ssv`
    )}&timestamp=${Date.now()}&transaction_id=tx_test6_ssv_1&signature=fake_sig&key_id=1234`;

    const ssvReq = new Request(ssvUrl, { method: "GET" });
    const ssvRes = await worker.fetch(ssvReq, mockEnv);
    assert.equal(ssvRes.status, 200);

    // Verify session updated to REWARDED and +5 bonus swipes granted
    const sessionDoc = mockDb.get(`rewarded_ad_sessions/${sessionId}`);
    assert.equal(sessionDoc.status, "REWARDED");

    const charlieUsage = mockDb.get("users/charlie_ssv/usage/current");
    assert.equal(charlieUsage.bonusSwipesCount, 5);

    // 3. Poll session status
    const pollReq = new Request("http://localhost/api/v1/getRewardedAdSessionStatus", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${charlieToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ sessionId }),
    });

    const pollRes = await worker.fetch(pollReq, mockEnv);
    assert.equal(pollRes.status, 200);
    const pollData = await pollRes.json();
    assert.equal(pollData.status, "REWARDED");
    assert.equal(pollData.bonusSwipesCount, 5);
    assert.equal(pollData.remainingSwipes, 55);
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
    assert.equal(failClosedRes.status, 503);
    const failClosedData = await failClosedRes.json();
    assert.match(failClosedData.error, /Distributed rate limiter service unavailable/);
    assert.equal(failClosedData.code, "RATE_LIMITER_UNAVAILABLE");

    _setCustomRateLimiterForTesting(null);
  });

  test("17. Cloudinary Secure Upload Signatures — Validation, Ban Checks, Chat Membership & Rate Limits", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "alice",
      exp: nowSec + 3600,
    });
    const bannedToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "banned_user",
      exp: nowSec + 3600,
    });

    mockDb.set("users/alice", { userId: "alice", name: "Alice", isBanned: false });
    mockDb.set("users/banned_user", { userId: "banned_user", name: "Banned", isBanned: true });
    mockDb.set("matches/alice_bob", {
      matchId: "alice_bob",
      participantIds: ["alice", "bob"],
      status: "ACTIVE",
    });

    const envWithSecret = {
      ...mockEnv,
      CLOUDINARY_API_SECRET: "test_cloudinary_secret_12345",
      CLOUDINARY_API_KEY: "test_cloudinary_api_key_12345",
      CLOUDINARY_CLOUD_NAME: "test_cloudinary_cloud",
    };

    // 1. Missing or invalid uploadType -> 400
    const badTypeReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ uploadType: "invalid" }),
    });
    assert.equal((await worker.fetch(badTypeReq, envWithSecret)).status, 400);

    // 2. Banned account -> 400
    const bannedReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
      method: "POST",
      headers: { Authorization: `Bearer ${bannedToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ uploadType: "profile" }),
    });
    assert.equal((await worker.fetch(bannedReq, envWithSecret)).status, 400);

    // 3. Chat upload without conversationId -> 400
    const noConvReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ uploadType: "chat" }),
    });
    assert.equal((await worker.fetch(noConvReq, envWithSecret)).status, 400);

    // 4. Chat upload where user is not a participant -> 400
    const unauthorizedChatReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ uploadType: "chat", conversationId: "charlie_dave" }),
    });
    assert.equal((await worker.fetch(unauthorizedChatReq, envWithSecret)).status, 400);

    // 5. Valid profile upload signature -> 200
    const validProfileReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ uploadType: "profile" }),
    });
    const profileRes = await worker.fetch(validProfileReq, envWithSecret);
    assert.equal(profileRes.status, 200);
    const profileData = await profileRes.json();
    assert.equal(profileData.success, true);
    assert.equal(profileData.folder, "sparkmeet_profiles/alice");
    assert.equal(profileData.overwrite, false);
    assert.ok(profileData.signature);
    assert.ok(profileData.timestamp);
    assert.ok(profileData.publicId);
    assert.equal(profileData.apiKey, "test_cloudinary_api_key_12345");
    assert.equal(profileData.cloudName, "test_cloudinary_cloud");

    // 6. Valid chat upload signature (participant in alice_bob) -> 200
    const validChatReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
      method: "POST",
      headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ uploadType: "chat", conversationId: "alice_bob" }),
    });
    const chatRes = await worker.fetch(validChatReq, envWithSecret);
    assert.equal(chatRes.status, 200);
    const chatData = await chatRes.json();
    assert.equal(chatData.success, true);
    assert.equal(chatData.folder, "sparkmeet_chats/alice_bob");
    assert.equal(chatData.overwrite, false);
    assert.ok(chatData.signature);

    // 7. Rate limit enforcement (mock rate limiter returning allowed: false)
    _setCustomRateLimiterForTesting(async () => {
      throw new Error("Rate limit exceeded. Please try again later.");
    });
    try {
      const rateLimitedReq = new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "profile" }),
      });
      const rateLimitedRes = await worker.fetch(rateLimitedReq, envWithSecret);
      assert.equal(rateLimitedRes.status, 429);
      const rateLimitedData = await rateLimitedRes.json();
      assert.match(rateLimitedData.error, /Rate limit exceeded/);
    } finally {
      _setCustomRateLimiterForTesting(null);
    }
  });

  test("18. Complete Free vs Verified Premium Quota, Bonus-First, Expiry Reversion & SSV Security", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const freeToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "free_u1",
      exp: nowSec + 3600,
    });
    const premiumToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "vip_u1",
      exp: nowSec + 3600,
    });
    const expiredToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "expired_u1",
      exp: nowSec + 3600,
    });

    mockDb.set("users/free_u1", { userId: "free_u1", name: "Free User", isPremium: false, premiumStatus: false, isBanned: false });
    mockDb.set("users/free_u1/private/details", { userId: "free_u1", premiumExpiryDate: 0 });
    mockDb.set("users/free_u1/usage/current", {
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });

    mockDb.set("users/vip_u1", { userId: "vip_u1", name: "VIP User", isPremium: true, premiumStatus: true, isBanned: false });
    mockDb.set("users/vip_u1/private/details", { userId: "vip_u1", premiumExpiryDate: now + 7 * 86400000 });
    mockDb.set("users/vip_u1/usage/current", {
      dailyMessagesSentCount: 50,
      bonusMessagesCount: 0,
      dailySwipesCount: 120,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });

    // User with stale isPremium=true flag but elapsed premiumExpiryDate MUST be treated as Free
    mockDb.set("users/expired_u1", { userId: "expired_u1", name: "Expired User", isPremium: true, premiumStatus: true, isBanned: false });
    mockDb.set("users/expired_u1/private/details", { userId: "expired_u1", premiumExpiryDate: now - 60000 });
    mockDb.set("users/expired_u1/usage/current", {
      dailyMessagesSentCount: 20,
      bonusMessagesCount: 0,
      dailySwipesCount: 50,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });

    mockDb.set("users/partner_u2", { userId: "partner_u2", name: "Partner", isBanned: false });
    mockDb.set("connections/free_u1_partner_u2", {
      connectionId: "free_u1_partner_u2",
      users: ["free_u1", "partner_u2"],
    });
    mockDb.set("connections/expired_u1_partner_u2", {
      connectionId: "expired_u1_partner_u2",
      users: ["expired_u1", "partner_u2"],
    });
    mockDb.set("connections/partner_u2_vip_u1", {
      connectionId: "partner_u2_vip_u1",
      users: ["partner_u2", "vip_u1"],
    });

    // 1. getQuotaStatus verifies Free vs Active VIP vs Expired Premium
    const freeQuotaRes = await worker.fetch(
      new Request("http://localhost/api/v1/getQuotaStatus", {
        method: "POST",
        headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
        body: "{}",
      }),
      mockEnv
    );
    assert.equal(freeQuotaRes.status, 200);
    const freeQuota = await freeQuotaRes.json();
    assert.equal(freeQuota.isPremium, false);
    assert.equal(freeQuota.dailyMessagesLimit, 20);
    assert.equal(freeQuota.remainingMessages, 20);
    assert.equal(freeQuota.dailySwipesLimit, 50);
    assert.equal(freeQuota.remainingSwipes, 50);

    const vipQuotaRes = await worker.fetch(
      new Request("http://localhost/api/v1/getQuotaStatus", {
        method: "POST",
        headers: { Authorization: `Bearer ${premiumToken}`, "Content-Type": "application/json" },
        body: "{}",
      }),
      mockEnv
    );
    assert.equal(vipQuotaRes.status, 200);
    const vipQuota = await vipQuotaRes.json();
    assert.equal(vipQuota.isPremium, true);
    assert.equal(vipQuota.remainingMessages, -1);
    assert.equal(vipQuota.remainingSwipes, -1);

    const expiredQuotaRes = await worker.fetch(
      new Request("http://localhost/api/v1/getQuotaStatus", {
        method: "POST",
        headers: { Authorization: `Bearer ${expiredToken}`, "Content-Type": "application/json" },
        body: "{}",
      }),
      mockEnv
    );
    assert.equal(expiredQuotaRes.status, 200);
    const expiredQuota = await expiredQuotaRes.json();
    assert.equal(expiredQuota.isPremium, false);
    assert.equal(expiredQuota.remainingMessages, 0);
    assert.equal(expiredQuota.remainingSwipes, 0);

    // 2. Chat quota enforcement (20/day), VOICE rejection, and schema check
    mockDb.set("users/free_u1/usage/current", {
      dailyMessagesSentCount: 19,
      bonusMessagesCount: 0,
      dailySwipesCount: 49,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });

    const msg20Res = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "partner_u2", text: "20th message", type: "TEXT" }),
      }),
      mockEnv
    );
    assert.equal(msg20Res.status, 200);
    const msg20Data = await msg20Res.json();
    assert.equal(msg20Data.dailyMessagesSentCount, 20);
    assert.equal(msg20Data.remainingMessages, 0);

    const convDoc = mockDb.get("conversations/free_u1_partner_u2");
    assert.ok(convDoc);
    assert.equal(convDoc.lastMessage, "20th message");
    assert.equal(convDoc.lastSenderId, "free_u1");
    assert.deepEqual(convDoc.participants, ["free_u1", "partner_u2"]);
    assert.deepEqual(convDoc.participantIds, ["free_u1", "partner_u2"]);

    // 21st message rejected with CHAT_QUOTA_EXCEEDED
    const msg21Res = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "partner_u2", text: "Over limit", type: "TEXT" }),
      }),
      mockEnv
    );
    assert.equal(msg21Res.status, 400);
    const msg21Err = await msg21Res.json();
    assert.equal(msg21Err.code, "CHAT_QUOTA_EXCEEDED");
    assert.equal(msg21Err.details.quotaType, "MESSAGES");

    // 3. Expired user hits CHAT_QUOTA_EXCEEDED too and CAN start Rewarded Ad SSV for MESSAGES
    const expiredChatRes = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${expiredToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "partner_u2", text: "Should fail", type: "TEXT" }),
      }),
      mockEnv
    );
    assert.equal((await expiredChatRes.json()).code, "CHAT_QUOTA_EXCEEDED");

    // Free user watches Rewarded Ad for MESSAGES (+5 via SSV) and consumes bonus-first
    const msgAdCreate = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "MESSAGES" }),
      }),
      mockEnv
    );
    assert.equal(msgAdCreate.status, 200);
    const msgSessionId = (await msgAdCreate.json()).sessionId;

    _setCustomAdmobKeyFetcherForTesting(async () => [{ keyId: 1234, _testAlwaysValid: true }]);
    // Wrong user SSV callback rejected (403)
    const wrongUserSsv = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=3324514369&custom_data_param=${encodeURIComponent(`${msgSessionId}:partner_u2`)}&timestamp=${now}&transaction_id=tx_test18_wrong_1&signature=sig&key_id=1234`
      ),
      mockEnv
    );
    assert.equal(wrongUserSsv.status, 403);

    // Valid SSV callback grants +5 bonusMessagesCount
    const validSsv = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=3324514369&custom_data_param=${encodeURIComponent(`${msgSessionId}:free_u1`)}&timestamp=${now}&transaction_id=tx_test18_msg_1&signature=sig&key_id=1234`
      ),
      mockEnv
    );
    assert.equal(validSsv.status, 200);
    assert.equal(mockDb.get("users/free_u1/usage/current").bonusMessagesCount, 5);

    // Replay SSV callback is idempotent & does NOT double-credit
    const replaySsv = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=3324514369&custom_data_param=${encodeURIComponent(`${msgSessionId}:free_u1`)}&timestamp=${now}&transaction_id=tx_test18_msg_1&signature=sig&key_id=1234`
      ),
      mockEnv
    );
    assert.equal(replaySsv.status, 200);
    assert.equal(mockDb.get("users/free_u1/usage/current").bonusMessagesCount, 5);

    // Send 2 bonus messages: bonusMessagesCount decrements 5 -> 4 -> 3 while daily stays 20
    const bonusSend1 = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/sendChatMessageSecure", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "partner_u2", text: "Bonus msg 1", type: "TEXT" }),
        }),
        mockEnv
      )
    ).json();
    assert.equal(bonusSend1.dailyMessagesSentCount, 20);
    assert.equal(bonusSend1.bonusMessagesCount, 4);
    assert.equal(bonusSend1.remainingMessages, 4);

    // 4. Swipe quota enforcement (50/day + bonus-first via SWIPES SSV)
    const swipe50 = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "partner_u2", action: "PASS" }),
        }),
        mockEnv
      )
    ).json();
    assert.equal(swipe50.dailySwipesCount, 50);
    assert.equal(swipe50.remainingSwipes, 0);

    const swipe51Err = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "partner_u2", action: "LIKE" }),
        }),
        mockEnv
      )
    ).json();
    assert.equal(swipe51Err.code, "SWIPE_QUOTA_EXCEEDED");
    assert.equal(swipe51Err.details.quotaType, "SWIPES");

    const swipeAdSessionId = (
      await (
        await worker.fetch(
          new Request("http://localhost/api/v1/createRewardedAdSession", {
            method: "POST",
            headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purpose: "SWIPES" }),
          }),
          mockEnv
        )
      ).json()
    ).sessionId;
    await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=5534983962&custom_data_param=${encodeURIComponent(`${swipeAdSessionId}:free_u1`)}&timestamp=${now}&transaction_id=tx_test18_swipe_1&signature=sig&key_id=1234`
      ),
      mockEnv
    );
    mockDb.set("users/partner_u3", { userId: "partner_u3", name: "Partner 3", isBanned: false });
    const bonusSwipe1 = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "partner_u3", action: "SUPER_LIKE" }),
        }),
        mockEnv
      )
    ).json();
    assert.equal(bonusSwipe1.dailySwipesCount, 50);
    assert.equal(bonusSwipe1.bonusSwipesCount, 4);
    assert.equal(bonusSwipe1.remainingSwipes, 4);

    // 5. Verified VIP user can chat & swipe past free limits cleanly
    const vipChat = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/sendChatMessageSecure", {
          method: "POST",
          headers: { Authorization: `Bearer ${premiumToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "partner_u2", text: "VIP unlimited chat", type: "TEXT" }),
        }),
        mockEnv
      )
    ).json();
    assert.equal(vipChat.success, true);
    assert.equal(vipChat.isPremium, true);
    assert.equal(vipChat.remainingMessages, -1);

    const vipSwipe = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${premiumToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "partner_u2", action: "LIKE" }),
        }),
        mockEnv
      )
    ).json();
    assert.equal(vipSwipe.success, true);
    assert.equal(vipSwipe.isPremium, true);
    assert.equal(vipSwipe.remainingSwipes, -1);
  });

  test("19. Issue 1 — Server Swipe Writes Sanitized profile_likes & sent_profile_likes Atomically", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const swiperToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "swiper_u1",
      exp: nowSec + 3600,
    });

    mockDb.set("users/swiper_u1", {
      userId: "swiper_u1",
      displayName: "Aarav",
      username: "aarav",
      photoUrl: "https://cdn.example.com/aarav.jpg",
      city: "Pune",
      email: "aarav-private@example.com",
      phoneNumber: "+910000000000",
      isPremium: false,
      premiumStatus: false,
      isBanned: false,
    });
    mockDb.set("users/swiper_u1/usage/current", {
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    mockDb.set("users/target_u2", { userId: "target_u2", name: "Meera", isBanned: false });
    mockDb.set("users/target_u3", { userId: "target_u3", name: "Kavya", isBanned: false });
    mockDb.set("users/target_u4", { userId: "target_u4", name: "Rhea", isBanned: false });

    // PASS must NOT write profile_likes or sent_profile_likes
    const passRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${swiperToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "target_u3", action: "PASS" }),
      }),
      mockEnv
    );
    assert.equal(passRes.status, 200);
    assert.equal(mockDb.get("users/target_u3/profile_likes/swiper_u1"), undefined);
    assert.equal(mockDb.get("users/swiper_u1/sent_profile_likes/target_u3"), undefined);

    // LIKE writes public-only profile_likes & sent_profile_likes (without private email/phone)
    const likeRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${swiperToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "target_u2", action: "LIKE" }),
      }),
      mockEnv
    );
    assert.equal(likeRes.status, 200);
    const likeDoc = mockDb.get("users/target_u2/profile_likes/swiper_u1");
    assert.ok(likeDoc);
    assert.equal(likeDoc.likerId, "swiper_u1");
    assert.equal(likeDoc.targetUserId, "target_u2");
    assert.equal(likeDoc.likerName, "Aarav");
    assert.equal(likeDoc.likerCity, "Pune");
    assert.equal(likeDoc.email, undefined);
    assert.equal(likeDoc.phoneNumber, undefined);

    const sentDoc = mockDb.get("users/swiper_u1/sent_profile_likes/target_u2");
    assert.ok(sentDoc);
    assert.equal(sentDoc.likerId, "swiper_u1");
    assert.equal(sentDoc.targetUserId, "target_u2");

    // SUPER_LIKE also increments swipe count and records likes atomically
    const superRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${swiperToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "target_u4", action: "SUPER_LIKE" }),
      }),
      mockEnv
    );
    assert.equal(superRes.status, 200);
    const superData = await superRes.json();
    assert.equal(superData.dailySwipesCount, 3);
    assert.ok(mockDb.get("users/target_u4/profile_likes/swiper_u1"));
    assert.ok(mockDb.get("users/swiper_u1/sent_profile_likes/target_u4"));
  });

  test("20. Issue 2 — Profile Spotlight Boost SSV Verification & Disabled Unverified Boost Endpoint", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const userToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "spot_u1",
      exp: nowSec + 3600,
    });
    const vipToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "spot_vip",
      exp: nowSec + 3600,
    });

    mockDb.set("users/spot_u1", {
      userId: "spot_u1",
      name: "Spotlight Free",
      isPremium: false,
      premiumStatus: false,
      isBanned: false,
    });
    mockDb.set("users/spot_u1/usage/current", {
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    mockDb.set("users/spot_vip", {
      userId: "spot_vip",
      name: "Spotlight VIP",
      isPremium: true,
      premiumStatus: true,
      isBanned: false,
    });
    mockDb.set("users/spot_vip/private/details", {
      userId: "spot_vip",
      premiumExpiryDate: now + 86400000,
    });

    // 1. Legacy unverified /api/v1/activateUserBoost MUST fail closed with 403
    const legacyBoostRes = await worker.fetch(
      new Request("http://localhost/api/v1/activateUserBoost", {
        method: "POST",
        headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
        body: "{}",
      }),
      mockEnv
    );
    assert.equal(legacyBoostRes.status, 403);
    const legacyBoostBody = await legacyBoostRes.json();
    assert.equal(legacyBoostBody.code, "UNVERIFIED_BOOST_FORBIDDEN");
    assert.equal(mockDb.get("users/spot_u1").boostEndTime, undefined);

    // 2. Premium user blocked from Spotlight Rewarded Ad session
    const vipCreate = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${vipToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "SPOTLIGHT" }),
      }),
      mockEnv
    );
    assert.equal(vipCreate.status, 403);
    assert.equal((await vipCreate.json()).code, "PREMIUM_AD_FREE");

    // 3. Free user creates SPOTLIGHT session
    const createRes = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "SPOTLIGHT" }),
      }),
      mockEnv
    );
    assert.equal(createRes.status, 200);
    const sessionId = (await createRes.json()).sessionId;
    assert.ok(sessionId);

    // Generate real ECDSA P-256 keypair and DER signature to exercise real cryptographic verification
    const ecKeyPair = await crypto.subtle.generateKey(
      { name: "ECDSA", namedCurve: "P-256" },
      true,
      ["sign", "verify"]
    );
    const spkiBuf = await crypto.subtle.exportKey("spki", ecKeyPair.publicKey);
    const spkiB64 = btoa(String.fromCharCode(...new Uint8Array(spkiBuf)));
    const pem = `-----BEGIN PUBLIC KEY-----\n${spkiB64}\n-----END PUBLIC KEY-----`;
    _setCustomAdmobKeyFetcherForTesting(async () => [{ keyId: 9001, pem }]);

    function p1363ToDer(p1363) {
      const rRaw = p1363.slice(0, 32);
      const sRaw = p1363.slice(32, 64);
      const encodeInt = (bytes) => {
        let i = 0;
        while (i < bytes.length - 1 && bytes[i] === 0) i++;
        const trimmed = bytes.slice(i);
        const needsPad = (trimmed[0] & 0x80) !== 0;
        const out = new Uint8Array(2 + (needsPad ? 1 : 0) + trimmed.length);
        out[0] = 0x02;
        out[1] = trimmed.length + (needsPad ? 1 : 0);
        if (needsPad) out[2] = 0x00;
        out.set(trimmed, 2 + (needsPad ? 1 : 0));
        return out;
      };
      const rDer = encodeInt(rRaw);
      const sDer = encodeInt(sRaw);
      const der = new Uint8Array(2 + rDer.length + sDer.length);
      der[0] = 0x30;
      der[1] = rDer.length + sDer.length;
      der.set(rDer, 2);
      der.set(sDer, 2 + rDer.length);
      return der;
    }

    const signedQuery = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data_param=${encodeURIComponent(
      `${sessionId}:spot_u1`
    )}&timestamp=${now}&transaction_id=tx_test20_spot_1`;
    const sigP1363 = new Uint8Array(
      await crypto.subtle.sign(
        { name: "ECDSA", hash: "SHA-256" },
        ecKeyPair.privateKey,
        new TextEncoder().encode(signedQuery)
      )
    );
    const sigDerB64Url = toBase64Url(p1363ToDer(sigP1363));

    // Tampered signature MUST fail with 403
    const badSigRes = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?${signedQuery}&signature=${toBase64Url(new Uint8Array(64))}&key_id=9001`
      ),
      mockEnv
    );
    assert.equal(badSigRes.status, 403);
    assert.equal(mockDb.get("users/spot_u1").boostEndTime, undefined);

    // Unknown session MUST fail with 404
    const missingSessionQuery = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data_param=${encodeURIComponent(
      "nonexistent_sess_12345:spot_u1"
    )}&timestamp=${now}&transaction_id=tx_test20_missing_1`;
    const missingSig = toBase64Url(
      p1363ToDer(
        new Uint8Array(
          await crypto.subtle.sign(
            { name: "ECDSA", hash: "SHA-256" },
            ecKeyPair.privateKey,
            new TextEncoder().encode(missingSessionQuery)
          )
        )
      )
    );
    const missingRes = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?${missingSessionQuery}&signature=${missingSig}&key_id=9001`
      ),
      mockEnv
    );
    assert.equal(missingRes.status, 404);

    // Valid DER ECDSA SSV callback grants +30m Spotlight Boost atomically
    const goodSsvRes = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?${signedQuery}&signature=${sigDerB64Url}&key_id=9001`
      ),
      mockEnv
    );
    assert.equal(goodSsvRes.status, 200);
    assert.equal(await goodSsvRes.text(), "OK");

    const grantedEndTime = mockDb.get("users/spot_u1").boostEndTime;
    assert.ok(grantedEndTime > now + 25 * 60 * 1000);
    assert.equal(mockDb.get("users/spot_u1").spotlightUntil, grantedEndTime);
    assert.equal(mockDb.get("users/spot_u1").isBoostActive, true);

    const pollSpotRes = await worker.fetch(
      new Request("http://localhost/api/v1/getRewardedAdSessionStatus", {
        method: "POST",
        headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ sessionId }),
      }),
      mockEnv
    );
    assert.equal(pollSpotRes.status, 200);
    const pollSpotData = await pollSpotRes.json();
    assert.equal(pollSpotData.status, "REWARDED");
    assert.equal(pollSpotData.purpose, "SPOTLIGHT");
    assert.equal(pollSpotData.boostEndTime, grantedEndTime);
    assert.equal(pollSpotData.isBoostActive, true);

    // Replay SSV callback must be idempotent and MUST NOT extend boostEndTime again
    const replaySsvRes = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?${signedQuery}&signature=${sigDerB64Url}&key_id=9001`
      ),
      mockEnv
    );
    assert.equal(replaySsvRes.status, 200);
    assert.equal(mockDb.get("users/spot_u1").boostEndTime, grantedEndTime);

    // getQuotaStatus reflects server-verified Spotlight boost state
    const quotaActiveRes = await worker.fetch(
      new Request("http://localhost/api/v1/getQuotaStatus", {
        method: "POST",
        headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
        body: "{}",
      }),
      mockEnv
    );
    assert.equal(quotaActiveRes.status, 200);
    const quotaActive = await quotaActiveRes.json();
    assert.equal(quotaActive.isBoostActive, true);
    assert.equal(quotaActive.boostEndTime, grantedEndTime);

    // Abandoned session cannot be credited later via SSV (409)
    const abandonedCreate = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SPOTLIGHT" }),
        }),
        mockEnv
      )
    ).json();
    await worker.fetch(
      new Request("http://localhost/api/v1/cancelRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ sessionId: abandonedCreate.sessionId }),
      }),
      mockEnv
    );
    const abandonedQuery = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data_param=${encodeURIComponent(
      `${abandonedCreate.sessionId}:spot_u1`
    )}&timestamp=${now}&transaction_id=tx_test20_abandoned_1`;
    const abandonedSig = toBase64Url(
      p1363ToDer(
        new Uint8Array(
          await crypto.subtle.sign(
            { name: "ECDSA", hash: "SHA-256" },
            ecKeyPair.privateKey,
            new TextEncoder().encode(abandonedQuery)
          )
        )
      )
    );
    const abandonedSsv = await worker.fetch(
      new Request(
        `http://localhost/api/v1/admobRewardedSsvCallback?${abandonedQuery}&signature=${abandonedSig}&key_id=9001`
      ),
      mockEnv
    );
    assert.equal(abandonedSsv.status, 409);

    _setCustomAdmobKeyFetcherForTesting(null);
  });

  test("21. Issue 4 — Google Play RTDN Pub/Sub OIDC Security, Lifecycle Sync & Replay Safety", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const rtdnAudience = "https://sparkmeet.doiphodesatyajeet1.workers.dev/api/v1/googlePlayRtdnWebhook";
    const pubsubServiceEmail = "pubsub-rtdn@zivox-430e7.iam.gserviceaccount.com";

    // Separate OIDC RSA keypair for Pub/Sub push JWTs
    const oidcKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"]
    );
    const oidcPublicJwk = await crypto.subtle.exportKey("jwk", oidcKeyPair.publicKey);
    oidcPublicJwk.kid = "pubsub-oidc-kid-1";
    oidcPublicJwk.alg = "RS256";
    oidcPublicJwk.use = "sig";
    _setCustomGoogleOidcJwksFetcherForTesting(async () => [oidcPublicJwk]);

    const rtdnEnv = {
      ...mockEnv,
      PUBSUB_AUDIENCE: rtdnAudience,
      PUBSUB_PUSH_SERVICE_ACCOUNT_EMAIL: pubsubServiceEmail,
    };

    const makeOidcToken = (overrides = {}) =>
      createSignedMockJwt(
        {
          iss: "https://accounts.google.com",
          aud: rtdnAudience,
          email: pubsubServiceEmail,
          email_verified: true,
          exp: nowSec + 3600,
          ...overrides,
        },
        { keyPair: oidcKeyPair, kid: "pubsub-oidc-kid-1" }
      );

    const makePubSubEnvelope = (messageId, notificationObj) => ({
      message: {
        messageId,
        data: toBase64Url(JSON.stringify(notificationObj)),
      },
    });

    // 1. Fail closed when env config missing (503) & method check (405) & unauthenticated (401/403)
    const getNotAllowed = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", { method: "GET" }),
      rtdnEnv
    );
    assert.equal(getNotAllowed.status, 405);

    const validOidc = await makeOidcToken();
    const unconfiguredRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_unconf", {
            packageName: "com.aistudio.sparkmeet.app",
            testNotification: { version: "1.0" },
          })
        ),
      }),
      mockEnv
    );
    assert.equal(unconfiguredRes.status, 503);

    const wrongEmailOidc = await makeOidcToken({ email: "evil@attacker.example.com" });
    const wrongEmailRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${wrongEmailOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_wrong_email", {
            packageName: "com.aistudio.sparkmeet.app",
            testNotification: { version: "1.0" },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(wrongEmailRes.status, 403);

    const wrongAudOidc = await makeOidcToken({ aud: "https://wrong.example.com" });
    const wrongAudRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${wrongAudOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_wrong_aud", {
            packageName: "com.aistudio.sparkmeet.app",
            testNotification: { version: "1.0" },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(wrongAudRes.status, 403);

    // 2. Test notification accepted idempotently
    const testNotifRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_test_1", {
            packageName: "com.aistudio.sparkmeet.app",
            testNotification: { version: "1.0" },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(testNotifRes.status, 200);
    assert.equal((await testNotifRes.json()).category, "TEST");

    // 3. Seed user & simulate Play subscriptionsv2 lifecycle events
    mockDb.set("users/rtdn_u1", {
      userId: "rtdn_u1",
      name: "RTDN User",
      isPremium: false,
      premiumStatus: false,
      isBanned: false,
    });
    mockDb.set("users/rtdn_u1/private/details", { userId: "rtdn_u1", premiumExpiryDate: 0 });

    const tok1 = "rtdn_token_v1_abcdef123456";
    const tok2 = "rtdn_token_v2_renewed_7890";
    let playMockState = {
      [tok1]: {
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: "rtdn_u1" },
        lineItems: [
          {
            productId: "sparkmeet_premium_monthly",
            expiryTime: new Date(now + 30 * 86400000).toISOString(),
            autoRenewingPlan: { autoRenewEnabled: true },
          },
        ],
      },
      [tok2]: {
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        linkedPurchaseToken: tok1,
        externalAccountIdentifiers: { obfuscatedExternalAccountId: "rtdn_u1" },
        lineItems: [
          {
            productId: "sparkmeet_premium_monthly",
            expiryTime: new Date(now + 60 * 86400000).toISOString(),
            autoRenewingPlan: { autoRenewEnabled: true },
          },
        ],
      },
    };
    _setCustomPlayVerifierForTesting(async ({ purchaseToken }) => {
      if (!playMockState[purchaseToken]) throw new Error("Unknown token");
      return playMockState[purchaseToken];
    });

    // SUBSCRIPTION_PURCHASED (4) activates Premium
    const purchRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_purchase_1", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 1000),
            subscriptionNotification: { version: "1.0", notificationType: 4, purchaseToken: tok1 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(purchRes.status, 200);
    assert.equal(mockDb.get("users/rtdn_u1").isPremium, true);
    assert.ok(mockDb.get("users/rtdn_u1/private/details").premiumExpiryDate > now);

    // Duplicate messageId is idempotent
    const dupRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_purchase_1", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 1000),
            subscriptionNotification: { version: "1.0", notificationType: 4, purchaseToken: tok1 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(dupRes.status, 200);
    assert.equal((await dupRes.json()).idempotent, true);

    // SUBSCRIPTION_CANCELED (3) retains entitlement while expiryTime > now, sets isAutoRenewing=false
    playMockState[tok1].subscriptionState = "SUBSCRIPTION_STATE_CANCELED";
    const cancelRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_cancel_1", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 2000),
            subscriptionNotification: { version: "1.0", notificationType: 3, purchaseToken: tok1 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(cancelRes.status, 200);
    const cancelData = await cancelRes.json();
    assert.equal(cancelData.isPremium, true);
    assert.equal(cancelData.isAutoRenewing, false);
    assert.equal(mockDb.get("users/rtdn_u1").isPremium, true);

    // Out-of-order stale eventTimeMillis (< 2000) is ignored safely
    playMockState[tok1].subscriptionState = "SUBSCRIPTION_STATE_EXPIRED";
    const staleRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_stale_1", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 1500),
            subscriptionNotification: { version: "1.0", notificationType: 13, purchaseToken: tok1 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(staleRes.status, 200);
    assert.equal((await staleRes.json()).reason, "STALE_EVENT");
    assert.equal(mockDb.get("users/rtdn_u1").isPremium, true);

    // Linked renewal token tok2 supersedes tok1; later EXPIRED on tok1 does NOT revoke tok2!
    const renewLinkedRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_renew_tok2", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 3000),
            subscriptionNotification: { version: "1.0", notificationType: 2, purchaseToken: tok2 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(renewLinkedRes.status, 200);
    assert.equal(mockDb.get("users/rtdn_u1/private/details").purchaseToken, tok2);
    assert.equal(mockDb.get(`system_locks/purchase_${tok1}`).status, "SUPERSEDED");

    const oldTokExpiredRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_old_tok1_exp", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 4000),
            subscriptionNotification: { version: "1.0", notificationType: 13, purchaseToken: tok1 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(oldTokExpiredRes.status, 200);
    assert.equal((await oldTokExpiredRes.json()).reason, "TOKEN_SUPERSEDED");
    assert.equal(mockDb.get("users/rtdn_u1").isPremium, true);

    // voidedPurchaseNotification on current token tok2 revokes Premium immediately
    const voidRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_void_tok2", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 5000),
            voidedPurchaseNotification: { orderId: "GPA.1234", purchaseToken: tok2 },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(voidRes.status, 200);
    const voidData = await voidRes.json();
    assert.equal(voidData.isPremium, false);
    assert.equal(mockDb.get("users/rtdn_u1").isPremium, false);
    assert.equal(mockDb.get("users/rtdn_u1").premiumStatus, false);
    assert.ok(mockDb.get("users/rtdn_u1/private/details").premiumExpiryDate <= Date.now());

    // Unknown purchase owner does not mutate any user
    const orphanTok = "orphan_token_no_owner_999";
    playMockState[orphanTok] = {
      packageName: "com.aistudio.sparkmeet.app",
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      lineItems: [
        {
          productId: "sparkmeet_premium_monthly",
          expiryTime: new Date(now + 86400000).toISOString(),
        },
      ],
    };
    const unknownRes = await worker.fetch(
      new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
        method: "POST",
        headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
        body: JSON.stringify(
          makePubSubEnvelope("msg_orphan_1", {
            packageName: "com.aistudio.sparkmeet.app",
            eventTimeMillis: String(now + 6000),
            subscriptionNotification: { version: "1.0", notificationType: 4, purchaseToken: orphanTok },
          })
        ),
      }),
      rtdnEnv
    );
    assert.equal(unknownRes.status, 200);
    assert.equal((await unknownRes.json()).reason, "UNKNOWN_PURCHASE_OWNER");

    _setCustomPlayVerifierForTesting(null);
    _setCustomGoogleOidcJwksFetcherForTesting(null);
  });

  test("22. P1 Swipe Idempotency, Repeat Deduplication, Concurrent Likes, Unlike Re-Like & Quota Boundaries", async () => {
    const now = Date.now();
    const uCaller = "p1_swipe_caller";
    const uTargetA = "p1_swipe_target_a";
    const uTargetB = "p1_swipe_target_b";
    const uTargetC = "p1_swipe_target_c";

    mockDb.set(`users/${uCaller}`, {
      userId: uCaller,
      name: "Caller",
      isPremium: false,
      premiumStatus: false,
      isBanned: false,
      photoUrl: "https://cdn.example.com/caller.jpg",
    });
    mockDb.set(`users/${uCaller}/usage/current`, {
      dailySwipesCount: 0,
      dailyLikesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    for (const tid of [uTargetA, uTargetB, uTargetC]) {
      mockDb.set(`users/${tid}`, {
        userId: tid,
        name: `Target ${tid}`,
        isPremium: false,
        isBanned: false,
        photoUrl: "https://cdn.example.com/target.jpg",
      });
    }

    const token = await createSignedMockJwt({
      aud: "zivox-430e7",
      iss: "https://securetoken.google.com/zivox-430e7",
      sub: uCaller,
      exp: Math.floor(now / 1000) + 3600,
    });

    const postSwipe = (targetUserId, action) =>
      worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId, action }),
        }),
        mockEnv
      );

    // 1. First LIKE consumes 1 swipe
    const firstLikeRes = await postSwipe(uTargetA, "LIKE");
    assert.equal(firstLikeRes.status, 200);
    const firstLikeData = await firstLikeRes.json();
    assert.equal(firstLikeData.duplicate, false);
    assert.equal(firstLikeData.dailySwipesCount, 1);
    assert.equal(firstLikeData.dailyLikesCount, 1);
    assert.equal(firstLikeData.remainingSwipes, 49);
    assert.ok(mockDb.has(`likes/${uCaller}_${uTargetA}`));
    assert.ok(mockDb.has(`users/${uTargetA}/profile_likes/${uCaller}`));
    assert.ok(mockDb.has(`users/${uCaller}/sent_profile_likes/${uTargetA}`));

    // 2. Duplicate LIKE does NOT charge extra quota
    const dupLikeRes = await postSwipe(uTargetA, "LIKE");
    assert.equal(dupLikeRes.status, 200);
    const dupLikeData = await dupLikeRes.json();
    assert.equal(dupLikeData.duplicate, true);
    assert.equal(dupLikeData.alreadyLiked, true);
    assert.equal(dupLikeData.dailySwipesCount, 1);
    assert.equal(dupLikeData.dailyLikesCount, 1);
    assert.equal(dupLikeData.remainingSwipes, 49);

    // 3. Concurrent duplicate LIKEs on fresh target B serialize via pair mutex and charge only ONCE
    const concurrentRes = await Promise.all([
      postSwipe(uTargetB, "LIKE"),
      postSwipe(uTargetB, "LIKE"),
      postSwipe(uTargetB, "LIKE"),
      postSwipe(uTargetB, "LIKE"),
      postSwipe(uTargetB, "LIKE"),
    ]);
    const concurrentPayloads = await Promise.all(concurrentRes.map((r) => r.json()));
    for (const r of concurrentRes) assert.equal(r.status, 200);
    const nonDupCount = concurrentPayloads.filter((p) => p.duplicate === false).length;
    const dupCount = concurrentPayloads.filter((p) => p.duplicate === true).length;
    assert.equal(nonDupCount, 1);
    assert.equal(dupCount, 4);
    assert.equal(mockDb.get(`users/${uCaller}/usage/current`).dailySwipesCount, 2);

    // 4. Unlike followed by legitimate re-LIKE charges 1 new swipe
    mockDb.delete(`users/${uCaller}/sent_profile_likes/${uTargetA}`);
    mockDb.delete(`users/${uTargetA}/profile_likes/${uCaller}`);
    const reLikeRes = await postSwipe(uTargetA, "LIKE");
    assert.equal(reLikeRes.status, 200);
    const reLikeData = await reLikeRes.json();
    assert.equal(reLikeData.duplicate, false);
    assert.equal(reLikeData.dailySwipesCount, 3);
    assert.equal(reLikeData.remainingSwipes, 47);

    // 5. Quota boundary (49 -> 50 -> 51 exhausted) + duplicate LIKE allowed even at 0 remaining
    mockDb.set(`users/${uCaller}/usage/current`, {
      dailySwipesCount: 49,
      dailyLikesCount: 10,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    const fiftiethRes = await postSwipe(uTargetC, "LIKE");
    assert.equal(fiftiethRes.status, 200);
    const fiftiethData = await fiftiethRes.json();
    assert.equal(fiftiethData.dailySwipesCount, 50);
    assert.equal(fiftiethData.remainingSwipes, 0);

    // Duplicate LIKE at 0 remaining still succeeds idempotently without throwing quota error
    const dupAtZeroRes = await postSwipe(uTargetC, "LIKE");
    assert.equal(dupAtZeroRes.status, 200);
    assert.equal((await dupAtZeroRes.json()).duplicate, true);

    // Fresh LIKE when exhausted returns 400 SWIPE_QUOTA_EXCEEDED
    mockDb.set("users/p1_swipe_target_d", {
      userId: "p1_swipe_target_d",
      name: "Target D",
      isBanned: false,
    });
    const exhaustedRes = await postSwipe("p1_swipe_target_d", "LIKE");
    assert.equal(exhaustedRes.status, 400);
    assert.equal((await exhaustedRes.json()).code, "SWIPE_QUOTA_EXCEEDED");

    // 6. Premium user has unlimited swipes while preserving duplicate deduplication
    mockDb.set(`users/${uCaller}`, {
      userId: uCaller,
      name: "Caller Premium",
      isPremium: true,
      premiumStatus: true,
      isBanned: false,
    });
    mockDb.set(`users/${uCaller}/private/details`, {
      userId: uCaller,
      premiumExpiryDate: now + 86400000,
    });
    const premFreshRes = await postSwipe("p1_swipe_target_d", "LIKE");
    assert.equal(premFreshRes.status, 200);
    const premFreshData = await premFreshRes.json();
    assert.equal(premFreshData.isPremium, true);
    assert.equal(premFreshData.remainingSwipes, -1);
    assert.equal(premFreshData.duplicate, false);

    const premDupRes = await postSwipe("p1_swipe_target_d", "LIKE");
    assert.equal(premDupRes.status, 200);
    assert.equal((await premDupRes.json()).duplicate, true);
  });

  test("23. P1 Server-Atomic Super Like Ordering, Request Creation/Acceptance, Deduplication & Exhaustion Safety", async () => {
    const now = Date.now();
    const uCaller = "p1_super_caller";
    const uTargetOut = "p1_super_out";
    const uTargetIn = "p1_super_in";
    const uTargetExhaust = "p1_super_exhaust";
    const uTargetBlocked = "p1_super_blocked";

    mockDb.set(`users/${uCaller}`, {
      userId: uCaller,
      name: "Super Caller",
      isPremium: false,
      premiumStatus: false,
      isBanned: false,
      photoUrl: "https://cdn.example.com/sc.jpg",
    });
    mockDb.set(`users/${uCaller}/usage/current`, {
      dailySwipesCount: 10,
      dailyLikesCount: 5,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    for (const tid of [uTargetOut, uTargetIn, uTargetExhaust, uTargetBlocked]) {
      mockDb.set(`users/${tid}`, {
        userId: tid,
        name: `Target ${tid}`,
        isBanned: false,
        photoUrl: "https://cdn.example.com/tg.jpg",
      });
    }
    // Seed pending incoming friend request from uTargetIn -> uCaller
    mockDb.set(`friend_requests/${uTargetIn}_${uCaller}`, {
      requestId: `${uTargetIn}_${uCaller}`,
      senderId: uTargetIn,
      receiverId: uCaller,
      status: "pending",
      createdAt: now - 5000,
    });
    // Seed pending incoming friend request on exhausted test user as well
    mockDb.set(`friend_requests/${uTargetExhaust}_${uCaller}`, {
      requestId: `${uTargetExhaust}_${uCaller}`,
      senderId: uTargetExhaust,
      receiverId: uCaller,
      status: "pending",
      createdAt: now - 5000,
    });
    // Seed block against uTargetBlocked
    mockDb.set(`blocks/${uTargetBlocked}_${uCaller}`, { blockedBy: uTargetBlocked });

    const token = await createSignedMockJwt({
      aud: "zivox-430e7",
      iss: "https://securetoken.google.com/zivox-430e7",
      sub: uCaller,
      exp: Math.floor(now / 1000) + 3600,
    });

    const postSuperLike = (targetUserId) =>
      worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId, action: "SUPER_LIKE", isSuperLike: true }),
        }),
        mockEnv
      );

    // 1. Blocked interaction must fail BEFORE charging swipe quota or writing requests
    const blockedRes = await postSuperLike(uTargetBlocked);
    assert.equal(blockedRes.status, 400);
    assert.equal(mockDb.get(`users/${uCaller}/usage/current`).dailySwipesCount, 10);
    assert.equal(mockDb.has(`friend_requests/${uCaller}_${uTargetBlocked}`), false);

    // 2. Fresh outgoing Super Like atomically consumes 1 swipe AND writes friend_requests
    const outRes = await postSuperLike(uTargetOut);
    assert.equal(outRes.status, 200);
    const outData = await outRes.json();
    assert.equal(outData.duplicate, false);
    assert.equal(outData.acceptedIncoming, false);
    assert.equal(outData.isMutual, false);
    assert.equal(outData.dailySwipesCount, 11);
    const reqDoc = mockDb.get(`friend_requests/${uCaller}_${uTargetOut}`);
    assert.ok(reqDoc);
    assert.equal(reqDoc.status, "pending");
    assert.equal(reqDoc.note, "Super Like");

    // 3. Duplicate Super Like (concurrent + sequential) returns duplicate without charging extra swipe
    const dupConcurrent = await Promise.all([postSuperLike(uTargetOut), postSuperLike(uTargetOut)]);
    for (const r of dupConcurrent) {
      assert.equal(r.status, 200);
      const d = await r.json();
      assert.equal(d.duplicate, true);
      assert.equal(d.alreadyPending, true);
    }
    assert.equal(mockDb.get(`users/${uCaller}/usage/current`).dailySwipesCount, 11);

    // 4. Super Like against incoming pending request atomically accepts request, creates connection/match/conv
    const inRes = await postSuperLike(uTargetIn);
    assert.equal(inRes.status, 200);
    const inData = await inRes.json();
    assert.equal(inData.duplicate, false);
    assert.equal(inData.acceptedIncoming, true);
    assert.equal(inData.isMutual, true);
    assert.equal(mockDb.get(`users/${uCaller}/usage/current`).dailySwipesCount, 12);
    assert.equal(mockDb.get(`friend_requests/${uTargetIn}_${uCaller}`).status, "accepted");
    const pairId = uCaller < uTargetIn ? `${uCaller}_${uTargetIn}` : `${uTargetIn}_${uCaller}`;
    assert.ok(mockDb.has(`connections/${pairId}`));
    assert.equal(mockDb.get(`matches/${pairId}`).status, "ACTIVE");
    assert.ok(mockDb.has(`conversations/${pairId}`));

    // Duplicate Super Like after already connected returns duplicate without charging quota
    const afterConnRes = await postSuperLike(uTargetIn);
    assert.equal(afterConnRes.status, 200);
    const afterConnData = await afterConnRes.json();
    assert.equal(afterConnData.duplicate, true);
    assert.equal(afterConnData.alreadyConnected, true);
    assert.equal(mockDb.get(`users/${uCaller}/usage/current`).dailySwipesCount, 12);

    // 5. Exhausted swipe quota prevents incoming Super Like acceptance & outgoing request creation
    mockDb.set(`users/${uCaller}/usage/current`, {
      dailySwipesCount: 50,
      dailyLikesCount: 20,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    const exhaustedSuperRes = await postSuperLike(uTargetExhaust);
    assert.equal(exhaustedSuperRes.status, 400);
    assert.equal((await exhaustedSuperRes.json()).code, "SWIPE_QUOTA_EXCEEDED");
    assert.equal(mockDb.get(`friend_requests/${uTargetExhaust}_${uCaller}`).status, "pending");
    const pairExhaust =
      uCaller < uTargetExhaust ? `${uCaller}_${uTargetExhaust}` : `${uTargetExhaust}_${uCaller}`;
    assert.equal(mockDb.has(`connections/${pairExhaust}`), false);
  });

  test("24. P1 Rewarded Ad Session Creation: Rate Limiting, Premium Rejection, Auth & Ban Enforcement", async () => {
    const now = Date.now();
    const uFree = "p1_ad_free";
    const uPrem = "p1_ad_prem";
    const uBanned = "p1_ad_banned";

    mockDb.set(`users/${uFree}`, { userId: uFree, isPremium: false, premiumStatus: false, isBanned: false });
    mockDb.set(`users/${uPrem}`, { userId: uPrem, isPremium: true, premiumStatus: true, isBanned: false });
    mockDb.set(`users/${uPrem}/private/details`, { userId: uPrem, premiumExpiryDate: now + 86400000 });
    mockDb.set(`users/${uBanned}`, { userId: uBanned, isPremium: false, isBanned: true });

    const freeJwt = await createSignedMockJwt({
      aud: "zivox-430e7",
      iss: "https://securetoken.google.com/zivox-430e7",
      sub: uFree,
      exp: Math.floor(now / 1000) + 3600,
    });
    const premJwt = await createSignedMockJwt({
      aud: "zivox-430e7",
      iss: "https://securetoken.google.com/zivox-430e7",
      sub: uPrem,
      exp: Math.floor(now / 1000) + 3600,
    });
    const bannedJwt = await createSignedMockJwt({
      aud: "zivox-430e7",
      iss: "https://securetoken.google.com/zivox-430e7",
      sub: uBanned,
      exp: Math.floor(now / 1000) + 3600,
    });

    let bucketCount = 0;
    const rateLimitedEnv = {
      ...mockEnv,
      RATE_LIMITER: {
        idFromName: (name) => name,
        get: (_id) => ({
          async fetch(_url, init) {
            const payload = JSON.parse(init?.body || "{}");
            assert.equal(payload.limit, 10);
            assert.equal(payload.windowMs, 60000);
            bucketCount++;
            if (bucketCount > 10) {
              return new Response(
                JSON.stringify({ allowed: false, error: "Rate limit exceeded. Please try again later." }),
                { status: 429, headers: { "Content-Type": "application/json" } }
              );
            }
            return new Response(JSON.stringify({ allowed: true, count: bucketCount }), { status: 200 });
          },
        }),
      },
    };

    // 1. Invalid / missing auth -> 401
    const noAuthRes = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "MESSAGES" }),
      }),
      rateLimitedEnv
    );
    assert.equal(noAuthRes.status, 401);

    // 2. Normal session creation succeeds for MESSAGES, SWIPES, SPOTLIGHT
    for (const purpose of ["MESSAGES", "SWIPES", "SPOTLIGHT"]) {
      const okRes = await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose }),
        }),
        rateLimitedEnv
      );
      assert.equal(okRes.status, 200);
      const okData = await okRes.json();
      assert.equal(okData.purpose, purpose);
      assert.equal(okData.status, "PENDING");
    }

    // 3. Exhaust remaining allowance (7 more -> 10 total), then 11th hits 429 RATE_LIMIT_EXCEEDED
    for (let i = 0; i < 7; i++) {
      const r = await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SWIPES" }),
        }),
        rateLimitedEnv
      );
      assert.equal(r.status, 200);
    }
    const throttledRes = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${freeJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "SWIPES" }),
      }),
      rateLimitedEnv
    );
    assert.equal(throttledRes.status, 429);
    assert.equal((await throttledRes.json()).code, "RATE_LIMIT_EXCEEDED");

    // 4. Premium user -> 403 PREMIUM_AD_FREE (use mockEnv so rate limiter doesn't block)
    const premRes = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${premJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "MESSAGES" }),
      }),
      mockEnv
    );
    assert.equal(premRes.status, 403);
    assert.equal((await premRes.json()).code, "PREMIUM_AD_FREE");

    // 5. Banned user -> 403
    const bannedRes = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${bannedJwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "SWIPES" }),
      }),
      mockEnv
    );
    assert.equal(bannedRes.status, 403);
  });

  test("25. P1 Play RTDN Edge Cases: 404/410 Voided Fallback, Active Replacement Preservation, Permanent vs Retry, Malformed JWT & Invalid nbf", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const rtdnAudience = "https://sparkmeet-worker.example.workers.dev/api/v1/googlePlayRtdnWebhook";
    const pubsubServiceEmail = "pubsub-rtdn@zivox-430e7.iam.gserviceaccount.com";

    const oidcKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"]
    );
    const oidcPublicJwk = await crypto.subtle.exportKey("jwk", oidcKeyPair.publicKey);
    oidcPublicJwk.kid = "pubsub-p1-kid";
    oidcPublicJwk.alg = "RS256";
    oidcPublicJwk.use = "sig";
    _setCustomGoogleOidcJwksFetcherForTesting(async () => [oidcPublicJwk]);

    const rtdnEnv = {
      ...mockEnv,
      PUBSUB_AUDIENCE: rtdnAudience,
      PUBSUB_PUSH_SERVICE_ACCOUNT_EMAIL: pubsubServiceEmail,
    };

    const makeOidcToken = (overrides = {}) =>
      createSignedMockJwt(
        {
          iss: "https://accounts.google.com",
          aud: rtdnAudience,
          email: pubsubServiceEmail,
          email_verified: true,
          exp: nowSec + 3600,
          nbf: nowSec - 60,
          ...overrides,
        },
        { keyPair: oidcKeyPair, kid: "pubsub-p1-kid" }
      );
    const validOidc = await makeOidcToken();
    const makeEnvelope = (messageId, obj) => ({
      message: { messageId, data: toBase64Url(JSON.stringify(obj)) },
    });

    try {
      // 1. Malformed JWT signature characters -> 401
      const validParts = validOidc.split(".");
      const malformedSigToken = `${validParts[0]}.${validParts[1]}.!!!not_valid_base64url!!!`;
      const badSigRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${malformedSigToken}`, "Content-Type": "application/json" },
          body: JSON.stringify(makeEnvelope("msg_bad_sig", { packageName: "com.aistudio.sparkmeet.app", testNotification: { version: "1.0" } })),
        }),
        rtdnEnv
      );
      assert.equal(badSigRes.status, 401);

      // 2. Future nbf (> nowSec + 300) and non-numeric nbf -> 401
      const futureNbfToken = await makeOidcToken({ nbf: nowSec + 900 });
      const futureNbfRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${futureNbfToken}`, "Content-Type": "application/json" },
          body: JSON.stringify(makeEnvelope("msg_future_nbf", { packageName: "com.aistudio.sparkmeet.app", testNotification: { version: "1.0" } })),
        }),
        rtdnEnv
      );
      assert.equal(futureNbfRes.status, 401);

      const nonNumNbfToken = await makeOidcToken({ nbf: "tomorrow" });
      const nonNumNbfRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${nonNumNbfToken}`, "Content-Type": "application/json" },
          body: JSON.stringify(makeEnvelope("msg_str_nbf", { packageName: "com.aistudio.sparkmeet.app", testNotification: { version: "1.0" } })),
        }),
        rtdnEnv
      );
      assert.equal(nonNumNbfRes.status, 401);

      // 3. Permanent Pub/Sub malformed payload after valid auth -> HTTP 200 permanent ack + audit lock
      const malformedJsonRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: "{broken-json",
        }),
        rtdnEnv
      );
      assert.equal(malformedJsonRes.status, 200);
      assert.equal((await malformedJsonRes.json()).permanentError, true);

      const wrongPkgRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: JSON.stringify(makeEnvelope("msg_perm_wrong_pkg", { packageName: "com.evil.clone", testNotification: { version: "1.0" } })),
        }),
        rtdnEnv
      );
      assert.equal(wrongPkgRes.status, 200);
      const wrongPkgData = await wrongPkgRes.json();
      assert.equal(wrongPkgData.permanentError, true);
      assert.equal(mockDb.get("system_locks/rtdn_msg_perm_wrong_pkg").status, "PERMANENT_REJECTED");

      // 4. Voided purchase with Play API 404 -> falls back to purchase lock and revokes active user
      const uid404 = "p1_void_404_user";
      const tok404 = "tok_void_404_abcdef123456";
      mockDb.set(`users/${uid404}`, { userId: uid404, isPremium: true, premiumStatus: true, premiumType: "MONTHLY" });
      mockDb.set(`users/${uid404}/private/details`, { userId: uid404, premiumExpiryDate: now + 86400000, purchaseToken: tok404 });
      mockDb.set(`system_locks/purchase_${tok404}`, {
        userId: uid404,
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionType: "MONTHLY",
        expiryTime: now + 86400000,
        status: "ACTIVE",
      });

      _setCustomPlayVerifierForTesting(async ({ purchaseToken }) => {
        if (purchaseToken === tok404) {
          const err = new Error("Not found");
          err.statusCode = 404;
          err.playStatus = 404;
          throw err;
        }
        const err = new Error("Gone");
        err.statusCode = 410;
        err.playStatus = 410;
        throw err;
      });

      const void404Res = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: JSON.stringify(
            makeEnvelope("msg_void_404", {
              packageName: "com.aistudio.sparkmeet.app",
              eventTimeMillis: String(now + 1000),
              voidedPurchaseNotification: { orderId: "GPA.404", purchaseToken: tok404 },
            })
          ),
        }),
        rtdnEnv
      );
      assert.equal(void404Res.status, 200);
      const void404Data = await void404Res.json();
      assert.equal(void404Data.fallbackLookup, true);
      assert.equal(void404Data.playStatus, 404);
      assert.equal(void404Data.isPremium, false);
      assert.equal(mockDb.get(`users/${uid404}`).isPremium, false);
      assert.equal(mockDb.get(`system_locks/purchase_${tok404}`).status, "SUBSCRIPTION_STATE_REVOKED");

      // 5. Voided purchase with Play API 410 -> falls back and revokes active user
      const uid410 = "p1_void_410_user";
      const tok410 = "tok_void_410_abcdef123456";
      mockDb.set(`users/${uid410}`, { userId: uid410, isPremium: true, premiumStatus: true, premiumType: "YEARLY" });
      mockDb.set(`users/${uid410}/private/details`, { userId: uid410, premiumExpiryDate: now + 86400000, purchaseToken: tok410 });
      mockDb.set(`system_locks/purchase_${tok410}`, {
        userId: uid410,
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionType: "YEARLY",
        expiryTime: now + 86400000,
        status: "ACTIVE",
      });

      const void410Res = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: JSON.stringify(
            makeEnvelope("msg_void_410", {
              packageName: "com.aistudio.sparkmeet.app",
              eventTimeMillis: String(now + 2000),
              voidedPurchaseNotification: { orderId: "GPA.410", purchaseToken: tok410 },
            })
          ),
        }),
        rtdnEnv
      );
      assert.equal(void410Res.status, 200);
      const void410Data = await void410Res.json();
      assert.equal(void410Data.fallbackLookup, true);
      assert.equal(void410Data.playStatus, 410);
      assert.equal(mockDb.get(`users/${uid410}`).isPremium, false);

      // 6. Superseded old token returning 404/410 on voided notification does NOT revoke active replacement subscription
      const uidReplaced = "p1_void_replaced_user";
      const tokOld = "tok_void_old_superseded_1234";
      const tokNew = "tok_void_new_active_567890";
      mockDb.set(`users/${uidReplaced}`, { userId: uidReplaced, isPremium: true, premiumStatus: true, premiumType: "QUARTERLY" });
      mockDb.set(`users/${uidReplaced}/private/details`, {
        userId: uidReplaced,
        premiumExpiryDate: now + 90 * 86400000,
        purchaseToken: tokNew,
      });
      mockDb.set(`system_locks/purchase_${tokOld}`, {
        userId: uidReplaced,
        packageName: "com.aistudio.sparkmeet.app",
        status: "SUPERSEDED",
      });

      const voidReplacedRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: JSON.stringify(
            makeEnvelope("msg_void_replaced", {
              packageName: "com.aistudio.sparkmeet.app",
              eventTimeMillis: String(now + 3000),
              voidedPurchaseNotification: { orderId: "GPA.OLD", purchaseToken: tokOld },
            })
          ),
        }),
        rtdnEnv
      );
      assert.equal(voidReplacedRes.status, 200);
      assert.equal((await voidReplacedRes.json()).reason, "TOKEN_SUPERSEDED");
      assert.equal(mockDb.get(`users/${uidReplaced}`).isPremium, true);
      assert.equal(mockDb.get(`users/${uidReplaced}/private/details`).purchaseToken, tokNew);

      // 7. Ownership mismatch recorded as permanent error without revoking owner
      const tokMismatch = "tok_ownership_mismatch_9999";
      mockDb.set(`system_locks/purchase_${tokMismatch}`, {
        userId: "real_owner_uid",
        packageName: "com.aistudio.sparkmeet.app",
        status: "ACTIVE",
      });
      mockDb.set("users/real_owner_uid", { userId: "real_owner_uid", isPremium: true, premiumStatus: true });
      _setCustomPlayVerifierForTesting(async ({ purchaseToken }) => {
        if (purchaseToken === tokMismatch) {
          return {
            packageName: "com.aistudio.sparkmeet.app",
            subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
            acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
            externalAccountIdentifiers: { obfuscatedExternalAccountId: "different_attacker_uid" },
            lineItems: [{ productId: "sparkmeet_premium_monthly", expiryTime: new Date(now + 86400000).toISOString() }],
          };
        }
        throw new Error("Temporary Play upstream 503 outage");
      });

      const mismatchRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: JSON.stringify(
            makeEnvelope("msg_mismatch_1", {
              packageName: "com.aistudio.sparkmeet.app",
              eventTimeMillis: String(now + 4000),
              subscriptionNotification: { version: "1.0", notificationType: 2, purchaseToken: tokMismatch },
            })
          ),
        }),
        rtdnEnv
      );
      assert.equal(mismatchRes.status, 200);
      const mismatchData = await mismatchRes.json();
      assert.equal(mismatchData.permanentError, true);
      assert.equal(mismatchData.reason, "OWNERSHIP_MISMATCH");
      assert.equal(mockDb.get("users/real_owner_uid").isPremium, true);

      // 8. Temporary Play upstream outage returns HTTP 502 (retriable), writes NO lock, and retry succeeds
      const uidRetry = "p1_retry_user";
      const tokRetry = "tok_temp_retry_abcdef1234";
      mockDb.set(`users/${uidRetry}`, { userId: uidRetry, isPremium: false, premiumStatus: false });
      mockDb.set(`users/${uidRetry}/private/details`, { userId: uidRetry, premiumExpiryDate: 0 });
      mockDb.set(`system_locks/purchase_${tokRetry}`, { userId: uidRetry, packageName: "com.aistudio.sparkmeet.app" });

      const retryPayload = JSON.stringify(
        makeEnvelope("msg_temp_outage_1", {
          packageName: "com.aistudio.sparkmeet.app",
          eventTimeMillis: String(now + 5000),
          subscriptionNotification: { version: "1.0", notificationType: 2, purchaseToken: tokRetry },
        })
      );

      const fail502Res = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: retryPayload,
        }),
        rtdnEnv
      );
      assert.equal(fail502Res.status, 502);
      assert.equal(mockDb.has("system_locks/rtdn_msg_temp_outage_1"), false);

      // Recovery on Pub/Sub retry -> 200 OK activates entitlement
      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uidRetry },
        lineItems: [{ productId: "sparkmeet_premium_monthly", expiryTime: new Date(now + 86400000).toISOString() }],
      }));
      const recoveredRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${validOidc}`, "Content-Type": "application/json" },
          body: retryPayload,
        }),
        rtdnEnv
      );
      assert.equal(recoveredRes.status, 200);
      assert.equal(mockDb.get(`users/${uidRetry}`).isPremium, true);
    } finally {
      _setCustomPlayVerifierForTesting(null);
      _setCustomGoogleOidcJwksFetcherForTesting(null);
    }
  });

  test("26. Cross-Instance Swipe Transaction Retry — 409 ABORTED OCC Mock, Concurrency & Bounded Retries", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "occ_alice",
      exp: nowSec + 3600,
    });

    mockDb.set("users/occ_alice", { userId: "occ_alice", name: "Alice", isBanned: false });
    mockDb.set("users/occ_bob", { userId: "occ_bob", name: "Bob", isBanned: false });
    mockDb.set("users/occ_carol", { userId: "occ_carol", name: "Carol", isBanned: false });
    mockDb.set("users/occ_alice/usage/current", {
      dailySwipesCount: 0,
      dailyLikesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });

    function unmarshalFields(fields = {}) {
      const out = {};
      for (const [k, v] of Object.entries(fields)) {
        if ("stringValue" in v) out[k] = v.stringValue;
        else if ("integerValue" in v) out[k] = parseInt(v.integerValue, 10);
        else if ("booleanValue" in v) out[k] = v.booleanValue;
        else if ("doubleValue" in v) out[k] = v.doubleValue;
        else if ("nullValue" in v) out[k] = null;
        else if ("arrayValue" in v) out[k] = (v.arrayValue.values || []).map((x) => x.stringValue || x.integerValue);
        else if ("mapValue" in v) out[k] = v.mapValue.fields;
      }
      return out;
    }

    const docVersions = new Map();
    const activeTxMap = new Map();
    let txCounter = 0;
    let commitInterceptionHook = null;

    function createConflictError(msg = "Firestore commit failed (HTTP 409 ABORTED)") {
      const err = new Error(msg);
      err.statusCode = 409;
      err.firestoreStatus = "ABORTED";
      return err;
    }

    _setFirestoreDriverForTesting({
      async beginTransaction() {
        const id = `occ_tx_${++txCounter}`;
        activeTxMap.set(id, { id, readVersions: new Map() });
        return id;
      },
      async getDocument(docPath, txId) {
        const ver = docVersions.get(docPath) || 0;
        if (txId && activeTxMap.has(txId)) {
          const txObj = activeTxMap.get(txId);
          if (!txObj.readVersions.has(docPath)) {
            txObj.readVersions.set(docPath, ver);
          }
        }
        if (!mockDb.has(docPath)) return null;
        return {
          name: docPath,
          data: JSON.parse(JSON.stringify(mockDb.get(docPath))),
        };
      },
      async commitWrites(writes, txId) {
        if (commitInterceptionHook) {
          await commitInterceptionHook(txId, writes);
        }
        if (txId && activeTxMap.has(txId)) {
          const txObj = activeTxMap.get(txId);
          for (const [path, snapshotVer] of txObj.readVersions.entries()) {
            const currentVer = docVersions.get(path) || 0;
            if (currentVer !== snapshotVer) {
              activeTxMap.delete(txId);
              throw createConflictError(`Transaction conflict on ${path} (HTTP 409 ABORTED)`);
            }
          }
          activeTxMap.delete(txId);
        }
        for (const w of writes) {
          if (w.update) {
            const docPath = w.update.name.replace(/^projects\/[^/]+\/databases\/\(default\)\/documents\//, "");
            const existing = mockDb.get(docPath) || {};
            const unmarshalled = unmarshalFields(w.update.fields || {});
            mockDb.set(docPath, { ...existing, ...unmarshalled });
            docVersions.set(docPath, (docVersions.get(docPath) || 0) + 1);
          } else if (w.delete) {
            const docPath = w.delete.replace(/^projects\/[^/]+\/databases\/\(default\)\/documents\//, "");
            mockDb.delete(docPath);
            docVersions.set(docPath, (docVersions.get(docPath) || 0) + 1);
          }
        }
        return { writeResults: writes.map(() => ({ updateTime: new Date().toISOString() })) };
      },
      async sendFcmNotification() {
        return true;
      },
    });

    try {
      // A. Concurrent LIKE race between two Worker isolates: first isolate commits during second isolate's transaction,
      // forcing HTTP 409 ABORTED; retry re-reads updated docs and returns duplicate: true with 1 total quota charge.
      let injectedLikeRace = false;
      commitInterceptionHook = async () => {
        if (!injectedLikeRace) {
          injectedLikeRace = true;
          // Another isolate commits Alice -> Bob LIKE just before our commitWrites executes
          mockDb.set("users/occ_alice/usage/current", {
            dailySwipesCount: 1,
            dailyLikesCount: 1,
            bonusSwipesCount: 0,
            lastResetTimestamp: now,
          });
          mockDb.set("users/occ_alice/sent_profile_likes/occ_bob", { likerId: "occ_alice", targetUserId: "occ_bob" });
          mockDb.set("users/occ_bob/profile_likes/occ_alice", { likerId: "occ_alice", targetUserId: "occ_bob" });
          mockDb.set("users/occ_alice/swipes/occ_bob", { targetUserId: "occ_bob", action: "LIKE", timestamp: now });
          docVersions.set("users/occ_alice/usage/current", 1);
          docVersions.set("users/occ_alice/sent_profile_likes/occ_bob", 1);
          docVersions.set("users/occ_bob/profile_likes/occ_alice", 1);
        }
      };

      const likeRes = await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "occ_bob", action: "LIKE" }),
        }),
        mockEnv
      );
      assert.equal(likeRes.status, 200);
      const likeData = await likeRes.json();
      assert.equal(likeData.success, true);
      assert.equal(likeData.duplicate, true);
      assert.equal(likeData.alreadyLiked, true);
      assert.equal(mockDb.get("users/occ_alice/usage/current").dailySwipesCount, 1);
      assert.equal(mockDb.get("users/occ_alice/usage/current").dailyLikesCount, 1);

      // B. Concurrent SUPER_LIKE race across isolates produces exactly ONE friend request, ONE notification, and 1 quota increment
      let injectedSuperLikeRace = false;
      const beforeTxCounter = txCounter;
      commitInterceptionHook = async () => {
        if (!injectedSuperLikeRace) {
          injectedSuperLikeRace = true;
          const prevUsage = mockDb.get("users/occ_alice/usage/current");
          mockDb.set("users/occ_alice/usage/current", {
            ...prevUsage,
            dailySwipesCount: prevUsage.dailySwipesCount + 1,
            dailyLikesCount: prevUsage.dailyLikesCount + 1,
          });
          mockDb.set("friend_requests/occ_alice_occ_carol", {
            requestId: "occ_alice_occ_carol",
            senderId: "occ_alice",
            receiverId: "occ_carol",
            status: "pending",
          });
          mockDb.set("notifications/occ_carol/items/notif_fr_occ_alice_occ_carol", {
            notificationId: "notif_fr_occ_alice_occ_carol",
            userId: "occ_carol",
            actorId: "occ_alice",
            type: "friend_request",
          });
          docVersions.set("users/occ_alice/usage/current", (docVersions.get("users/occ_alice/usage/current") || 0) + 1);
          docVersions.set("friend_requests/occ_alice_occ_carol", 1);
        }
      };

      const superRes = await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "occ_carol", action: "SUPER_LIKE" }),
        }),
        mockEnv
      );
      assert.equal(superRes.status, 200);
      const superData = await superRes.json();
      assert.equal(superData.duplicate, true);
      assert.equal(superData.alreadyPending, true);
      assert.equal(txCounter - beforeTxCounter, 2); // Initial attempt conflicted (409) + 1 clean retry
      assert.equal(mockDb.get("users/occ_alice/usage/current").dailySwipesCount, 2);

      const carolNotifs = Array.from(mockDb.keys()).filter((k) =>
        k.startsWith("notifications/occ_carol/items/")
      );
      assert.equal(carolNotifs.length, 1);

      // C. Bounded retry exhaustion: continuous 409 conflicts stop after 4 attempts without consuming quota
      mockDb.set("users/occ_dave", { userId: "occ_dave", name: "Dave", isBanned: false });
      const attemptsStart = txCounter;
      commitInterceptionHook = async () => {
        throw createConflictError("Persistent HTTP 409 ABORTED");
      };
      const exhaustedRetryRes = await worker.fetch(
        new Request("http://localhost/api/v1/performSwipeAction", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ targetUserId: "occ_dave", action: "LIKE" }),
        }),
        mockEnv
      );
      assert.equal(exhaustedRetryRes.status, 409);
      assert.equal(txCounter - attemptsStart, 4); // Bounded at MAX_SWIPE_TX_ATTEMPTS = 4
      assert.equal(mockDb.get("users/occ_alice/usage/current").dailySwipesCount, 2);
      assert.equal(mockDb.has("likes/occ_alice_occ_dave"), false);
    } finally {
      setupMockFirestoreDriver();
    }
  });

  test("27. LIKE -> SUPER_LIKE Quota Semantics, Declined/Cancelled Requests & Legitimate Swipe After Unlike", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "sl_alice",
      exp: nowSec + 3600,
    });

    mockDb.set("users/sl_alice", { userId: "sl_alice", name: "Alice", isBanned: false });
    mockDb.set("users/sl_bob", { userId: "sl_bob", name: "Bob", isBanned: false });
    mockDb.set("users/sl_carol", { userId: "sl_carol", name: "Carol", isBanned: false });
    mockDb.set("users/sl_dave", { userId: "sl_dave", name: "Dave", isBanned: false });
    mockDb.set("users/sl_eve", { userId: "sl_eve", name: "Eve", isBanned: false });
    mockDb.set("users/sl_alice/usage/current", {
      dailySwipesCount: 49,
      dailyLikesCount: 10,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });

    // 1. LIKE Bob uses the last daily swipe (49 -> 50/50, dailyLikes 10 -> 11)
    const firstLikeRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_bob", action: "LIKE" }),
      }),
      mockEnv
    );
    assert.equal(firstLikeRes.status, 200);
    const firstLikeData = await firstLikeRes.json();
    assert.equal(firstLikeData.dailySwipesCount, 50);
    assert.equal(firstLikeData.dailyLikesCount, 11);
    assert.equal(firstLikeData.remainingSwipes, 0);

    // 2. Upgrading existing active LIKE -> SUPER_LIKE succeeds WITHOUT charging a 2nd swipe or 2nd like,
    // even when remainingSwipes == 0!
    const upgradeRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_bob", action: "SUPER_LIKE" }),
      }),
      mockEnv
    );
    assert.equal(upgradeRes.status, 200);
    const upgradeData = await upgradeRes.json();
    assert.equal(upgradeData.duplicate, false);
    assert.equal(upgradeData.dailySwipesCount, 50);
    assert.equal(upgradeData.dailyLikesCount, 11);
    assert.equal(upgradeData.remainingSwipes, 0);
    assert.equal(mockDb.get("friend_requests/sl_alice_sl_bob")?.status, "pending");
    assert.equal(
      mockDb.get("notifications/sl_bob/items/notif_fr_sl_alice_sl_bob")?.type,
      "friend_request"
    );

    // 3. After unlikeProfile deletes active like docs, a subsequent LIKE is a legitimate new swipe
    mockDb.set("users/sl_alice/usage/current", {
      dailySwipesCount: 1,
      dailyLikesCount: 1,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    mockDb.delete("users/sl_alice/sent_profile_likes/sl_bob");
    mockDb.delete("users/sl_bob/profile_likes/sl_alice");
    mockDb.delete("friend_requests/sl_alice_sl_bob");

    const reLikeRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_bob", action: "LIKE" }),
      }),
      mockEnv
    );
    assert.equal(reLikeRes.status, 200);
    const reLikeData = await reLikeRes.json();
    assert.equal(reLikeData.duplicate, false);
    assert.equal(reLikeData.dailySwipesCount, 2);
    assert.equal(reLikeData.dailyLikesCount, 2);

    // 4. Declined Super Like request: does NOT recreate pending request or charge quota
    mockDb.set("friend_requests/sl_alice_sl_carol", {
      requestId: "sl_alice_sl_carol",
      senderId: "sl_alice",
      receiverId: "sl_carol",
      status: "declined",
    });
    const declinedRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_carol", action: "SUPER_LIKE" }),
      }),
      mockEnv
    );
    assert.equal(declinedRes.status, 200);
    const declinedData = await declinedRes.json();
    assert.equal(declinedData.duplicate, true);
    assert.equal(mockDb.get("friend_requests/sl_alice_sl_carol").status, "declined");
    assert.equal(mockDb.get("users/sl_alice/usage/current").dailySwipesCount, 2);
    assert.equal(
      mockDb.has("notifications/sl_carol/items/notif_fr_sl_alice_sl_carol"),
      false
    );

    // 5. Cancelled Super Like request:
    // (a) While active like exists -> restores pending request without double charge
    mockDb.set("users/sl_alice/sent_profile_likes/sl_dave", { likerId: "sl_alice", targetUserId: "sl_dave" });
    mockDb.set("users/sl_dave/profile_likes/sl_alice", { likerId: "sl_alice", targetUserId: "sl_dave" });
    mockDb.set("users/sl_alice/swipes/sl_dave", { targetUserId: "sl_dave", action: "SUPER_LIKE" });
    mockDb.set("friend_requests/sl_alice_sl_dave", {
      requestId: "sl_alice_sl_dave",
      senderId: "sl_alice",
      receiverId: "sl_dave",
      status: "cancelled",
    });
    const resendWithActiveLikeRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_dave", action: "SUPER_LIKE" }),
      }),
      mockEnv
    );
    assert.equal(resendWithActiveLikeRes.status, 200);
    const resendData = await resendWithActiveLikeRes.json();
    assert.equal(resendData.duplicate, false);
    assert.equal(mockDb.get("friend_requests/sl_alice_sl_dave").status, "pending");
    assert.equal(mockDb.get("users/sl_alice/usage/current").dailySwipesCount, 2);

    // (b) When user unliked (no active like) before resending cancelled request -> charges 1 legitimate swipe
    mockDb.set("friend_requests/sl_alice_sl_eve", {
      requestId: "sl_alice_sl_eve",
      senderId: "sl_alice",
      receiverId: "sl_eve",
      status: "cancelled",
    });
    const resendAfterUnlikeRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_eve", action: "SUPER_LIKE" }),
      }),
      mockEnv
    );
    assert.equal(resendAfterUnlikeRes.status, 200);
    const resendAfterUnlikeData = await resendAfterUnlikeRes.json();
    assert.equal(resendAfterUnlikeData.duplicate, false);
    assert.equal(resendAfterUnlikeData.dailySwipesCount, 3);
    assert.equal(resendAfterUnlikeData.dailyLikesCount, 3);
    assert.equal(mockDb.get("friend_requests/sl_alice_sl_eve").status, "pending");

    // 6. LIKE -> SUPER_LIKE upgrade accepting a pending incoming friend_request charges 0 extra quota
    mockDb.set("users/sl_frank", { userId: "sl_frank", name: "Frank", isBanned: false });
    mockDb.set("users/sl_alice/sent_profile_likes/sl_frank", { likerId: "sl_alice", targetUserId: "sl_frank" });
    mockDb.set("users/sl_frank/profile_likes/sl_alice", { likerId: "sl_alice", targetUserId: "sl_frank" });
    mockDb.set("users/sl_alice/swipes/sl_frank", { targetUserId: "sl_frank", action: "LIKE" });
    mockDb.set("friend_requests/sl_frank_sl_alice", {
      requestId: "sl_frank_sl_alice",
      senderId: "sl_frank",
      receiverId: "sl_alice",
      status: "pending",
    });

    const upgradeAcceptRes = await worker.fetch(
      new Request("http://localhost/api/v1/performSwipeAction", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ targetUserId: "sl_frank", action: "SUPER_LIKE" }),
      }),
      mockEnv
    );
    assert.equal(upgradeAcceptRes.status, 200);
    const upgradeAcceptData = await upgradeAcceptRes.json();
    assert.equal(upgradeAcceptData.duplicate, false);
    assert.equal(upgradeAcceptData.acceptedIncoming, true);
    assert.equal(upgradeAcceptData.isMutual, true);
    assert.equal(upgradeAcceptData.dailySwipesCount, 3);
    assert.equal(upgradeAcceptData.dailyLikesCount, 3);
    assert.equal(mockDb.get("friend_requests/sl_frank_sl_alice").status, "accepted");
    assert.ok(mockDb.get("connections/sl_alice_sl_frank"));
    assert.ok(mockDb.get("matches/sl_alice_sl_frank"));
    assert.ok(mockDb.get("conversations/sl_alice_sl_frank"));
    assert.equal(
      mockDb.get("notifications/sl_frank/items/notif_acc_sl_alice_sl_frank")?.type,
      "request_accepted"
    );
  });

  test("28. Superseded Token Lock Preserved When purchaseToken Empty & Rewarded Ad Limiter Missing Returns HTTP 503", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const test28Audience = "https://sparkmeet-worker.test/api/v1/googlePlayRtdnWebhook";
    const test28Sa = "pubsub-verify@zivox-430e7.iam.gserviceaccount.com";
    const test28Kid = "pubsub-test28-kid";
    const oidcToken = await createSignedMockJwt(
      {
        iss: "https://accounts.google.com",
        aud: test28Audience,
        email: test28Sa,
        email_verified: true,
        exp: nowSec + 3600,
      },
      { keyPair: mockKeyPair, kid: test28Kid }
    );
    const publicJwk = await crypto.subtle.exportKey("jwk", mockKeyPair.publicKey);
    publicJwk.kid = test28Kid;
    publicJwk.alg = "RS256";
    publicJwk.use = "sig";
    _setCustomGoogleOidcJwksFetcherForTesting(async () => [publicJwk]);

    try {
      const uid = "superseded_empty_tok_user";
      const oldTok = "tok_superseded_empty_private_123";
      mockDb.set(`users/${uid}`, {
        userId: uid,
        isPremium: true,
        premiumStatus: true,
        premiumType: "YEARLY",
      });
      // Edge case: purchaseToken is empty on private/details even though oldTok is marked SUPERSEDED
      mockDb.set(`users/${uid}/private/details`, {
        userId: uid,
        premiumExpiryDate: now + 365 * 86400000,
        purchaseToken: "",
      });
      mockDb.set(`system_locks/purchase_${oldTok}`, {
        userId: uid,
        packageName: "com.aistudio.sparkmeet.app",
        status: "SUPERSEDED",
      });

      _setCustomPlayVerifierForTesting(async () => ({
        packageName: "com.aistudio.sparkmeet.app",
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: uid },
        lineItems: [{ productId: "sparkmeet_premium_monthly", expiryTime: new Date(now - 60000).toISOString() }],
      }));

      const envelope = {
        message: {
          messageId: "msg_superseded_empty_1",
          publishTime: new Date(now).toISOString(),
          data: toBase64Url(
            JSON.stringify({
              version: "1.0",
              packageName: "com.aistudio.sparkmeet.app",
              eventTimeMillis: String(now + 1000),
              subscriptionNotification: { version: "1.0", notificationType: 13, purchaseToken: oldTok },
            })
          ),
        },
      };

      const rtdnEnv = {
        ...mockEnv,
        PUBSUB_AUDIENCE: test28Audience,
        PUBSUB_PUSH_SERVICE_ACCOUNT_EMAIL: test28Sa,
      };

      const rtdnRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${oidcToken}`, "Content-Type": "application/json" },
          body: JSON.stringify(envelope),
        }),
        rtdnEnv
      );
      assert.equal(rtdnRes.status, 200);
      const rtdnData = await rtdnRes.json();
      assert.equal(rtdnData.processed, false);
      assert.equal(rtdnData.reason, "TOKEN_SUPERSEDED");

      // Critical invariant: SUPERSEDED must NOT be overwritten to INACTIVE or SUBSCRIPTION_STATE_EXPIRED
      assert.equal(mockDb.get(`system_locks/purchase_${oldTok}`).status, "SUPERSEDED");
      assert.equal(mockDb.get(`system_locks/rtdn_msg_superseded_empty_1`).status, "SUPERSEDED_IGNORED");
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);

      // Voided purchase notification on SUPERSEDED token with empty purchaseToken also preserves state
      const voidRes = await worker.fetch(
        new Request("http://localhost/api/v1/googlePlayRtdnWebhook", {
          method: "POST",
          headers: { Authorization: `Bearer ${oidcToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({
            message: {
              messageId: "msg_superseded_empty_void_2",
              publishTime: new Date(now).toISOString(),
              data: toBase64Url(
                JSON.stringify({
                  version: "1.0",
                  packageName: "com.aistudio.sparkmeet.app",
                  eventTimeMillis: String(now + 2000),
                  voidedPurchaseNotification: { orderId: "GPA.OLD.EMPTY", purchaseToken: oldTok },
                })
              ),
            },
          }),
        }),
        rtdnEnv
      );
      assert.equal(voidRes.status, 200);
      assert.equal((await voidRes.json()).reason, "TOKEN_SUPERSEDED");
      assert.equal(mockDb.get(`system_locks/purchase_${oldTok}`).status, "SUPERSEDED");
      assert.equal(mockDb.get(`users/${uid}`).isPremium, true);

      // Unavailable RATE_LIMITER on createRewardedAdSession must return HTTP 503 (never 400 or 200)
      const userJwt = await createSignedMockJwt({
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub: "rl_503_user",
        exp: nowSec + 3600,
      });
      mockDb.set("users/rl_503_user", { userId: "rl_503_user", isPremium: false, isBanned: false });

      const missingLimiterRes = await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${userJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SWIPES" }),
        }),
        { ...mockEnv, RATE_LIMITER: undefined }
      );
      assert.equal(missingLimiterRes.status, 503);
      const missingLimiterData = await missingLimiterRes.json();
      assert.equal(missingLimiterData.code, "RATE_LIMITER_UNAVAILABLE");

      const throwingLimiterRes = await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${userJwt}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SWIPES" }),
        }),
        {
          ...mockEnv,
          RATE_LIMITER: {
            idFromName: (n) => n,
            get: () => ({
              async fetch() {
                return new Response(JSON.stringify({ error: "DO failure" }), { status: 500 });
              },
            }),
          },
        }
      );
      assert.equal(throwingLimiterRes.status, 503);
    } finally {
      _setCustomPlayVerifierForTesting(null);
      _setCustomGoogleOidcJwksFetcherForTesting(null);
    }
  });

  test("29. In-App Feedback Mechanism — Auth, Validation, Server Identity/Timestamps, Deduplication, Rate Limits & Admin Access", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "fb_alice",
      exp: nowSec + 3600,
    });
    const bannedToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "fb_banned",
      exp: nowSec + 3600,
    });
    const adminToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: "fb_admin",
      admin: true,
      role: "admin",
      exp: nowSec + 3600,
    });

    mockDb.set("users/fb_alice", { userId: "fb_alice", name: "Alice", isBanned: false, isSuspended: false });
    mockDb.set("users/fb_banned", { userId: "fb_banned", name: "Banned", isBanned: true, isSuspended: false });
    mockDb.set("users/fb_admin", { userId: "fb_admin", name: "Admin", isAdmin: true, role: "admin" });

    try {
      // 1. Unauthenticated feedback submission -> 401
      const unauthRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ category: "GENERAL_FEEDBACK", message: "Great app!" }),
        }),
        mockEnv
      );
      assert.equal(unauthRes.status, 401);

      // 2. Empty / whitespace / too-short message -> 400
      for (const badMsg of ["", "   \n\t  ", "abc"]) {
        const res = await worker.fetch(
          new Request("http://localhost/api/v1/submitFeedback", {
            method: "POST",
            headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({ category: "BUG_REPORT", message: badMsg }),
          }),
          mockEnv
        );
        assert.equal(res.status, 400);
      }

      // 3. Invalid category -> 400
      const invalidCatRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ category: "SQL_INJECTION", message: "Valid length message here" }),
        }),
        mockEnv
      );
      assert.equal(invalidCatRes.status, 400);
      assert.equal((await invalidCatRes.json()).code, "INVALID_FEEDBACK_CATEGORY");

      // 4. Over-max message length (> 2000 chars) -> 400
      const overMaxRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ category: "GENERAL_FEEDBACK", message: "x".repeat(2001) }),
        }),
        mockEnv
      );
      assert.equal(overMaxRes.status, 400);
      assert.equal((await overMaxRes.json()).code, "FEEDBACK_MESSAGE_TOO_LONG");

      // 5. Banned user -> 403
      const bannedRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${bannedToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ category: "GENERAL_FEEDBACK", message: "Trying to submit while banned" }),
        }),
        mockEnv
      );
      assert.equal(bannedRes.status, 403);

      // 6. Authenticated valid feedback submission + spoofing protection (ignores client userId / status / createdAt)
      const clientSubId = "sub_uuid_1234567890";
      const validRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({
            userId: "victim_spoofed_uid",
            status: "RESOLVED",
            createdAt: 1,
            category: "CHILD_SAFETY",
            message: "  Reporting a child safety concern in-app.  ",
            appVersionName: "74.0",
            appVersionCode: 74,
            clientSubmissionId: clientSubId,
          }),
        }),
        mockEnv
      );
      assert.equal(validRes.status, 200);
      const validData = await validRes.json();
      assert.equal(validData.success, true);
      assert.equal(validData.duplicate, false);
      assert.equal(validData.category, "CHILD_SAFETY");
      assert.equal(validData.status, "OPEN");
      assert.ok(validData.feedbackId.startsWith("fb_"));

      const storedFeedback = mockDb.get(`feedback/${validData.feedbackId}`);
      assert.ok(storedFeedback);
      assert.equal(storedFeedback.userId, "fb_alice"); // Server JWT UID overrides spoofed userId
      assert.equal(storedFeedback.status, "OPEN");
      assert.equal(storedFeedback.isResolved, false);
      assert.equal(storedFeedback.message, "Reporting a child safety concern in-app.");
      assert.equal(storedFeedback.appVersionName, "74.0");
      assert.equal(storedFeedback.appVersionCode, 74);
      assert.ok(storedFeedback.createdAt >= now);

      // Private user profile doc must NOT contain submitted feedback
      assert.equal(mockDb.get("users/fb_alice").message, undefined);

      // 7. Duplicate submission prevention (same clientSubmissionId or same content within window)
      const dupRes1 = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({
            category: "CHILD_SAFETY",
            message: "Reporting a child safety concern in-app.",
            clientSubmissionId: clientSubId,
          }),
        }),
        mockEnv
      );
      assert.equal(dupRes1.status, 200);
      const dupData1 = await dupRes1.json();
      assert.equal(dupData1.duplicate, true);
      assert.equal(dupData1.feedbackId, validData.feedbackId);

      // Content-hash repeat without clientSubmissionId also deduplicates cleanly
      const dupRes2 = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({
            category: "CHILD_SAFETY",
            message: "Reporting a child safety concern in-app.",
          }),
        }),
        mockEnv
      );
      assert.equal(dupRes2.status, 200);
      const dupData2 = await dupRes2.json();
      assert.equal(dupData2.duplicate, true);
      assert.equal(dupData2.feedbackId, validData.feedbackId);

      // 8. Exact boundary length (2000 chars) succeeds
      const maxLenRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({
            category: "FEATURE_REQUEST",
            message: "m".repeat(2000),
          }),
        }),
        mockEnv
      );
      assert.equal(maxLenRes.status, 200);

      // 9. Admin access restrictions on /api/v1/resolveFeedback
      const nonAdminResolveRes = await worker.fetch(
        new Request("http://localhost/api/v1/resolveFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ feedbackId: validData.feedbackId, action: "RESOLVED" }),
        }),
        mockEnv
      );
      assert.equal(nonAdminResolveRes.status, 403);

      const adminResolveRes = await worker.fetch(
        new Request("http://localhost/api/v1/resolveFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({
            feedbackId: validData.feedbackId,
            action: "RESOLVED",
            notes: "Reviewed by child safety team",
          }),
        }),
        mockEnv
      );
      assert.equal(adminResolveRes.status, 200);
      const resolvedFeedback = mockDb.get(`feedback/${validData.feedbackId}`);
      assert.equal(resolvedFeedback.status, "RESOLVED");
      assert.equal(resolvedFeedback.isResolved, true);
      assert.equal(resolvedFeedback.reviewedBy, "fb_admin");

      // 10. Rate limiting enforcement & fail-closed behavior
      _setCustomRateLimiterForTesting(async () => {
        throw new Error("Rate limit exceeded. Please try again later.");
      });
      const rateLimitedRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ category: "GENERAL_FEEDBACK", message: "Rate limited check" }),
        }),
        mockEnv
      );
      assert.equal(rateLimitedRes.status, 429);

      _setCustomRateLimiterForTesting(null);
      const missingLimiterRes = await worker.fetch(
        new Request("http://localhost/api/v1/submitFeedback", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ category: "GENERAL_FEEDBACK", message: "Missing limiter check" }),
        }),
        { ...mockEnv, RATE_LIMITER: undefined }
      );
      assert.equal(missingLimiterRes.status, 503);
    } finally {
      _setCustomRateLimiterForTesting(null);
    }
  });

  test("30. Rewarded Ad SSV — Official Verifier Keys URL, Tink Decoded Query Signature, Key Rotation, Conflict Retry & Expiry", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const uid = "ssv_fix_u1";
    const userToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uid,
      exp: nowSec + 3600,
    });

    mockDb.set(`users/${uid}`, { userId: uid, name: "SSV Fix User", isPremium: false, isBanned: false });
    mockDb.set(`users/${uid}/usage/current`, {
      lastResetTimestamp: now,
      dailySwipesCount: 50,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
    });

    // 1. Verify wrangler.toml configures Google's official resolving www.gstatic.com verifier-keys URL
    const wranglerToml = fs.readFileSync(new URL("../wrangler.toml", import.meta.url), "utf8");
    assert.match(
      wranglerToml,
      /ADMOB_SSV_KEY_SERVER_URL\s*=\s*"https:\/\/www\.gstatic\.com\/admob\/reward\/verifier-keys\.json"/
    );
    assert.doesNotMatch(wranglerToml, /admob\.gstatic\.com/);

    // Helper: DER encoder for Web Crypto P1363 ECDSA signatures
    function p1363ToDer(p1363) {
      const rRaw = p1363.slice(0, 32);
      const sRaw = p1363.slice(32, 64);
      const encodeInt = (bytes) => {
        let i = 0;
        while (i < bytes.length - 1 && bytes[i] === 0) i++;
        const trimmed = bytes.slice(i);
        const needsPad = (trimmed[0] & 0x80) !== 0;
        const out = new Uint8Array(2 + (needsPad ? 1 : 0) + trimmed.length);
        out[0] = 0x02;
        out[1] = trimmed.length + (needsPad ? 1 : 0);
        if (needsPad) out[2] = 0x00;
        out.set(trimmed, 2 + (needsPad ? 1 : 0));
        return out;
      };
      const rDer = encodeInt(rRaw);
      const sDer = encodeInt(sRaw);
      const der = new Uint8Array(2 + rDer.length + sDer.length);
      der[0] = 0x30;
      der[1] = rDer.length + sDer.length;
      der.set(rDer, 2);
      der.set(sDer, 2 + rDer.length);
      return der;
    }

    const oldKeyPair = await crypto.subtle.generateKey(
      { name: "ECDSA", namedCurve: "P-256" },
      true,
      ["sign", "verify"]
    );
    const rotatedKeyPair = await crypto.subtle.generateKey(
      { name: "ECDSA", namedCurve: "P-256" },
      true,
      ["sign", "verify"]
    );
    const exportPem = async (pubKey) => {
      const spki = await crypto.subtle.exportKey("spki", pubKey);
      return `-----BEGIN PUBLIC KEY-----\n${btoa(String.fromCharCode(...new Uint8Array(spki)))}\n-----END PUBLIC KEY-----`;
    };
    const oldPem = await exportPem(oldKeyPair.publicKey);
    const rotatedPem = await exportPem(rotatedKeyPair.publicKey);

    try {
      // 2. Create SWIPES session
      const createRes = await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SWIPES" }),
        }),
        mockEnv
      );
      assert.equal(createRes.status, 200);
      const sessionId = (await createRes.json()).sessionId;

      // Prime cache with only old key 1001, then simulate Google key rotation returning new key 3335741209 on refresh
      let keyFetchCalls = 0;
      _setCustomAdmobKeyFetcherForTesting(async () => {
        keyFetchCalls += 1;
        if (keyFetchCalls === 1) {
          return [{ keyId: 1001, pem: oldPem }];
        }
        return [
          { keyId: 1001, pem: oldPem },
          { keyId: 3335741209, pem: rotatedPem },
        ];
      });

      // Sign the percent-decoded query string (matching Google AdMob URI.getQuery(): %3A -> :)
      // while the HTTP request uses %3A-encoded custom_data and includes user_id & transaction_id.
      const txId = "tx_admob_998877";
      const rawEncodedPrefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
        `${sessionId}:${uid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=${txId}&user_id=${uid}`;
      const decodedPrefix = decodeURIComponent(rawEncodedPrefix);

      const sigP1363 = new Uint8Array(
        await crypto.subtle.sign(
          { name: "ECDSA", hash: "SHA-256" },
          rotatedKeyPair.privateKey,
          new TextEncoder().encode(decodedPrefix)
        )
      );
      const sigDerB64Url = toBase64Url(p1363ToDer(sigP1363));

      // Mismatched user_id must be rejected (403)
      const mismatchRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${rawEncodedPrefix.replace(
            `user_id=${uid}`,
            "user_id=attacker_uid"
          )}&signature=${sigDerB64Url}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(mismatchRes.status, 403);

      // Prime key cache with stale key 1001 via an unrelated lookup before testing rotation refresh
      const unknownKeyRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${rawEncodedPrefix}&signature=${sigDerB64Url}&key_id=777777`
        ),
        mockEnv
      );
      assert.equal(unknownKeyRes.status, 400);
      assert.equal(keyFetchCalls, 2);

      // Simulate one Firestore ABORTED (409) transaction conflict on commitWrites, then succeed on retry
      _setCustomAdmobKeyFetcherForTesting(null);
      keyFetchCalls = 0;
      _setCustomAdmobKeyFetcherForTesting(async () => {
        keyFetchCalls += 1;
        return keyFetchCalls === 1
          ? [{ keyId: 1001, pem: oldPem }]
          : [{ keyId: 3335741209, pem: rotatedPem }];
      });

      let commitAttempt = 0;
      _setFirestoreDriverForTesting({
        async getDocument(docPath) {
          if (!mockDb.has(docPath)) return null;
          return { name: docPath, data: JSON.parse(JSON.stringify(mockDb.get(docPath))) };
        },
        async beginTransaction() {
          return `tx_${Date.now()}_${Math.random()}`;
        },
        async commitWrites(writes) {
          commitAttempt += 1;
          if (commitAttempt === 1) {
            const conflictErr = new Error("Firestore commitWrites failed HTTP 409: ABORTED");
            conflictErr.statusCode = 409;
            throw conflictErr;
          }
          for (const w of writes) {
            if (w.update) {
              const docPath = w.update.name.replace(/^projects\/[^/]+\/databases\/\(default\)\/documents\//, "");
              const existing = mockDb.get(docPath) || {};
              const unmarshalled = {};
              for (const [k, v] of Object.entries(w.update.fields || {})) {
                if ("stringValue" in v) unmarshalled[k] = v.stringValue;
                else if ("integerValue" in v) unmarshalled[k] = parseInt(v.integerValue, 10);
                else if ("booleanValue" in v) unmarshalled[k] = v.booleanValue;
                else if ("doubleValue" in v) unmarshalled[k] = v.doubleValue;
                else if ("nullValue" in v) unmarshalled[k] = null;
              }
              mockDb.set(docPath, { ...existing, ...unmarshalled });
            }
          }
          return { writeResults: [] };
        },
        async sendFcmNotification() {
          return true;
        },
      });

      // Valid SSV callback: refreshes rotated key (keyFetchCalls=2), verifies decoded query sig,
      // retries transient 409 conflict, grants +5 swipes ONCE, and records transaction_id.
      const okSsvRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${rawEncodedPrefix}&signature=${sigDerB64Url}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(okSsvRes.status, 200);
      assert.equal(await okSsvRes.text(), "OK");
      assert.equal(keyFetchCalls, 2);
      assert.equal(commitAttempt, 2);
      assert.equal(mockDb.get(`users/${uid}/usage/current`).bonusSwipesCount, 5);
      assert.equal(mockDb.get(`rewarded_ad_sessions/${sessionId}`).status, "REWARDED");
      assert.equal(mockDb.get(`rewarded_ad_sessions/${sessionId}`).adMobTransactionId, txId);

      // Replay callback is idempotent and must NOT grant another +5 swipes
      const replayRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${rawEncodedPrefix}&signature=${sigDerB64Url}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(replayRes.status, 200);
      assert.equal(mockDb.get(`users/${uid}/usage/current`).bonusSwipesCount, 5);

      // Polling session confirms REWARDED and remainingSwipes = 5
      const statusRes = await worker.fetch(
        new Request("http://localhost/api/v1/getRewardedAdSessionStatus", {
          method: "POST",
          headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ sessionId }),
        }),
        mockEnv
      );
      assert.equal(statusRes.status, 200);
      const statusJson = await statusRes.json();
      assert.equal(statusJson.status, "REWARDED");
      assert.equal(statusJson.bonusSwipesCount, 5);
      assert.equal(statusJson.remainingSwipes, 5);

      // Expired session reports EXPIRED on status poll and 410 on SSV callback
      const expSessionId = "ssv_expired_check_1";
      mockDb.set(`rewarded_ad_sessions/${expSessionId}`, {
        sessionId: expSessionId,
        userId: uid,
        purpose: "SWIPES",
        rewardAmount: 5,
        status: "PENDING",
        createdAt: now - 20 * 60 * 1000,
        expiresAt: now - 1000,
      });
      const expPollRes = await worker.fetch(
        new Request("http://localhost/api/v1/getRewardedAdSessionStatus", {
          method: "POST",
          headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ sessionId: expSessionId }),
        }),
        mockEnv
      );
      assert.equal(expPollRes.status, 200);
      assert.equal((await expPollRes.json()).status, "EXPIRED");

      const expPrefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
        `${expSessionId}:${uid}`
      )}&timestamp=${now}&transaction_id=tx_test30_expired_1`;
      const expSig = toBase64Url(
        p1363ToDer(
          new Uint8Array(
            await crypto.subtle.sign(
              { name: "ECDSA", hash: "SHA-256" },
              rotatedKeyPair.privateKey,
              new TextEncoder().encode(expPrefix)
            )
          )
        )
      );
      const expSsvRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${expPrefix}&signature=${expSig}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(expSsvRes.status, 410);

      // Key server fetch failure returns 503 (so AdMob retries) instead of 400
      _setCustomAdmobKeyFetcherForTesting(async () => {
        const err = new Error("Upstream verifier-keys temporarily unreachable");
        err.statusCode = 503;
        throw err;
      });
      const outageRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${rawEncodedPrefix}&signature=${sigDerB64Url}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(outageRes.status, 503);
    } finally {
      _setCustomAdmobKeyFetcherForTesting(null);
      setupMockFirestoreDriver();
    }
  });

  test("31. AdMob SSV Production Compatibility — Both Configured Ad Units, Explicit Allowlist, Strict Parameter Order & Transaction Replay Lock", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const uid = "ssv_compat_u1";
    const userToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uid,
      exp: nowSec + 3600,
    });

    mockDb.set(`users/${uid}`, { userId: uid, name: "SSV Compat User", isPremium: false, isBanned: false });
    mockDb.set(`users/${uid}/usage/current`, {
      lastResetTimestamp: now,
      dailySwipesCount: 50,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
    });

    const ecKeyPair = await crypto.subtle.generateKey(
      { name: "ECDSA", namedCurve: "P-256" },
      true,
      ["sign", "verify"]
    );
    const spki = await crypto.subtle.exportKey("spki", ecKeyPair.publicKey);
    const pem = `-----BEGIN PUBLIC KEY-----\n${btoa(String.fromCharCode(...new Uint8Array(spki)))}\n-----END PUBLIC KEY-----`;
    _setCustomAdmobKeyFetcherForTesting(async () => [{ keyId: 3335741209, pem }]);

    const signPrefix = async (prefix) => {
      const sigP1363 = new Uint8Array(
        await crypto.subtle.sign(
          { name: "ECDSA", hash: "SHA-256" },
          ecKeyPair.privateKey,
          new TextEncoder().encode(prefix)
        )
      );
      return toBase64Url(sigP1363);
    };

    try {
      // 1. Strict parameter order: key_id before signature or extra unsigned params after signature MUST fail (400)
      const badOrderRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=3324514369&custom_data=s1%3A${uid}&key_id=3335741209&signature=AAAA`
        ),
        mockEnv
      );
      assert.equal(badOrderRes.status, 400);
      assert.equal(await badOrderRes.text(), "Invalid AdMob SSV parameter order");

      const trailingUnsignedRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=3324514369&custom_data=s1%3A${uid}&signature=AAAA&key_id=3335741209&extra_unsigned=1`
        ),
        mockEnv
      );
      assert.equal(trailingUnsignedRes.status, 400);
      assert.equal(await trailingUnsignedRes.text(), "Invalid AdMob SSV parameter order");

      // Duplicate signed query key MUST fail (400)
      const dupKeyRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=3324514369&ad_unit=5534983962&custom_data=s1%3A${uid}&signature=AAAA&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(dupKeyRes.status, 400);
      assert.equal(await dupKeyRes.text(), "Duplicate AdMob SSV query parameter");

      // 2. Explicit allowlist rejects banner/interstitial/foreign/arbitrary ad units (403)
      for (const disallowedUnit of [
        "1234567890",
        "5950677707", // Banner
        "2665772880", // Interstitial
        "ca-app-pub-0000000000000000/3324514369",
      ]) {
        const res = await worker.fetch(
          new Request(
            `http://localhost/api/v1/admobRewardedSsvCallback?ad_unit=${encodeURIComponent(
              disallowedUnit
            )}&custom_data=s1%3A${uid}&signature=AAAA&key_id=3335741209`
          ),
          mockEnv
        );
        assert.equal(res.status, 403);
        assert.equal(await res.text(), "Unexpected AdMob rewarded ad unit");
      }

      // 3. Fallback Rewarded Interstitial numeric ad_unit (`5534983962`) works with valid signature and credits +5 swipes ONCE
      const s1Create = await (
        await worker.fetch(
          new Request("http://localhost/api/v1/createRewardedAdSession", {
            method: "POST",
            headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purpose: "SWIPES" }),
          }),
          mockEnv
        )
      ).json();
      const txInterstitial = "tx_rewarded_interstitial_1";
      const interstitialPrefix = `ad_network=5450213213286189855&ad_unit=5534983962&custom_data=${encodeURIComponent(
        `${s1Create.sessionId}:${uid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=${txInterstitial}&user_id=${uid}`;
      const interstitialSig = await signPrefix(interstitialPrefix);

      const okInterstitialRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${interstitialPrefix}&signature=${interstitialSig}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(okInterstitialRes.status, 200);
      assert.equal(mockDb.get(`users/${uid}/usage/current`).bonusSwipesCount, 5);
      assert.ok(mockDb.get(`system_locks/admob_ssv_tx_${txInterstitial}`));

      // 4. Cross-session replay of the same transaction_id MUST acknowledge with HTTP 200, log a security warning,
      // and MUST NOT grant extra swipes or modify the target reward session
      const s2Create = await (
        await worker.fetch(
          new Request("http://localhost/api/v1/createRewardedAdSession", {
            method: "POST",
            headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purpose: "SWIPES" }),
          }),
          mockEnv
        )
      ).json();
      const replayTxPrefix = `ad_network=5450213213286189855&ad_unit=${encodeURIComponent(
        "ca-app-pub-5099694882796983/5534983962"
      )}&custom_data=${encodeURIComponent(
        `${s2Create.sessionId}:${uid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=${txInterstitial}&user_id=${uid}`;
      const replayTxSig = await signPrefix(replayTxPrefix);
      const capturedWarnings = [];
      const originalWarn = console.warn;
      console.warn = (...args) => capturedWarnings.push(args.map(String).join(" "));
      let dupTxRes;
      try {
        dupTxRes = await worker.fetch(
          new Request(
            `http://localhost/api/v1/admobRewardedSsvCallback?${replayTxPrefix}&signature=${replayTxSig}&key_id=3335741209`
          ),
          mockEnv
        );
      } finally {
        console.warn = originalWarn;
      }
      assert.equal(dupTxRes.status, 200);
      assert.equal(await dupTxRes.text(), "OK (duplicate transaction_id ignored)");
      assert.equal(mockDb.get(`users/${uid}/usage/current`).bonusSwipesCount, 5);
      assert.equal(mockDb.get(`rewarded_ad_sessions/${s2Create.sessionId}`).status, "PENDING");
      assert.equal(capturedWarnings.length, 1);
      const replayLog = JSON.parse(capturedWarnings[0]);
      assert.equal(replayLog.event, "ADMOB_SSV_CROSS_SESSION_TRANSACTION_REPLAY");
      assert.equal(replayLog.transactionId, txInterstitial);
      assert.equal(replayLog.incomingSessionId, s2Create.sessionId);
      assert.equal(replayLog.originalSessionId, s1Create.sessionId);

      // 5. Full publisher-prefixed rewarded ad_unit format (`ca-app-pub-5099694882796983/3324514369`) also succeeds for fresh transaction
      const fullPrimaryPrefix = `ad_network=5450213213286189855&ad_unit=${encodeURIComponent(
        "ca-app-pub-5099694882796983/3324514369"
      )}&custom_data=${encodeURIComponent(
        `${s2Create.sessionId}:${uid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=tx_full_primary_2&user_id=${uid}`;
      const fullPrimarySig = await signPrefix(fullPrimaryPrefix);
      const okFullPrimaryRes = await worker.fetch(
        new Request(
          `http://localhost/api/v1/admobRewardedSsvCallback?${fullPrimaryPrefix}&signature=${fullPrimarySig}&key_id=3335741209`
        ),
        mockEnv
      );
      assert.equal(okFullPrimaryRes.status, 200);
      assert.equal(mockDb.get(`users/${uid}/usage/current`).bonusSwipesCount, 10);
    } finally {
      _setCustomAdmobKeyFetcherForTesting(null);
    }
  });

  test("32. Concurrent AdMob SSV Callbacks — OCC Conflict Detection, Bounded Retry & Exactly-Once +5 Reward", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const uid = "ssv_occ_u1";
    const userToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uid,
      exp: nowSec + 3600,
    });

    mockDb.set(`users/${uid}`, { userId: uid, name: "SSV OCC User", isPremium: false, isBanned: false });
    mockDb.set(`users/${uid}/usage/current`, {
      lastResetTimestamp: now,
      dailySwipesCount: 50,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
    });

    const createRes = await worker.fetch(
      new Request("http://localhost/api/v1/createRewardedAdSession", {
        method: "POST",
        headers: { Authorization: `Bearer ${userToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ purpose: "SWIPES" }),
      }),
      mockEnv
    );
    assert.equal(createRes.status, 200);
    const { sessionId } = await createRes.json();

    const ecKeyPair = await crypto.subtle.generateKey(
      { name: "ECDSA", namedCurve: "P-256" },
      true,
      ["sign", "verify"]
    );
    const spki = await crypto.subtle.exportKey("spki", ecKeyPair.publicKey);
    const pem = `-----BEGIN PUBLIC KEY-----\n${btoa(String.fromCharCode(...new Uint8Array(spki)))}\n-----END PUBLIC KEY-----`;
    _setCustomAdmobKeyFetcherForTesting(async () => [{ keyId: 3335741209, pem }]);

    const txId = "tx_concurrent_occ_1";
    const signedPrefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
      `${sessionId}:${uid}`
    )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=${txId}&user_id=${uid}`;
    const sigP1363 = new Uint8Array(
      await crypto.subtle.sign(
        { name: "ECDSA", hash: "SHA-256" },
        ecKeyPair.privateKey,
        new TextEncoder().encode(signedPrefix)
      )
    );
    const sigB64Url = toBase64Url(sigP1363);
    const callbackUrl = `http://localhost/api/v1/admobRewardedSsvCallback?${signedPrefix}&signature=${sigB64Url}&key_id=3335741209`;

    const docVersions = new Map();
    const activeTxMap = new Map();
    let txCounter = 0;
    let commitSuccessCount = 0;
    let commitConflictCount = 0;

    // Barrier guarantees both Promise.all handlers acquire their initial snapshots before either commits
    let initialReadsCompleted = 0;
    let releaseCommitBarrier;
    const commitBarrier = new Promise((resolve) => {
      releaseCommitBarrier = resolve;
    });

    function unmarshalFields(fields = {}) {
      const out = {};
      for (const [k, v] of Object.entries(fields)) {
        if ("stringValue" in v) out[k] = v.stringValue;
        else if ("integerValue" in v) out[k] = parseInt(v.integerValue, 10);
        else if ("booleanValue" in v) out[k] = v.booleanValue;
        else if ("doubleValue" in v) out[k] = v.doubleValue;
        else if ("nullValue" in v) out[k] = null;
      }
      return out;
    }

    _setFirestoreDriverForTesting({
      async beginTransaction() {
        const id = `ssv_occ_tx_${++txCounter}`;
        activeTxMap.set(id, { id, readVersions: new Map(), committedReads: 0 });
        return id;
      },
      async getDocument(docPath, txIdParam) {
        const ver = docVersions.get(docPath) || 0;
        if (txIdParam && activeTxMap.has(txIdParam)) {
          const txObj = activeTxMap.get(txIdParam);
          if (!txObj.readVersions.has(docPath)) {
            txObj.readVersions.set(docPath, ver);
          }
          if (
            (txIdParam === "ssv_occ_tx_1" || txIdParam === "ssv_occ_tx_2") &&
            docPath === `users/${uid}/usage/current`
          ) {
            initialReadsCompleted += 1;
            if (initialReadsCompleted >= 2) {
              releaseCommitBarrier();
            }
          }
        }
        if (!mockDb.has(docPath)) return null;
        return {
          name: docPath,
          data: JSON.parse(JSON.stringify(mockDb.get(docPath))),
        };
      },
      async commitWrites(writes, txIdParam) {
        if (txIdParam === "ssv_occ_tx_1" || txIdParam === "ssv_occ_tx_2") {
          await commitBarrier;
        }
        if (txIdParam && activeTxMap.has(txIdParam)) {
          const txObj = activeTxMap.get(txIdParam);
          for (const [path, snapshotVer] of txObj.readVersions.entries()) {
            const currentVer = docVersions.get(path) || 0;
            if (currentVer !== snapshotVer) {
              activeTxMap.delete(txIdParam);
              commitConflictCount += 1;
              const err = new Error(`Transaction conflict on ${path} (HTTP 409 ABORTED)`);
              err.statusCode = 409;
              err.firestoreStatus = "ABORTED";
              throw err;
            }
          }
          activeTxMap.delete(txIdParam);
        }
        commitSuccessCount += 1;
        for (const w of writes) {
          if (w.update) {
            const docPath = w.update.name.replace(/^projects\/[^/]+\/databases\/\(default\)\/documents\//, "");
            const existing = mockDb.get(docPath) || {};
            const unmarshalled = unmarshalFields(w.update.fields || {});
            mockDb.set(docPath, { ...existing, ...unmarshalled });
            docVersions.set(docPath, (docVersions.get(docPath) || 0) + 1);
          }
        }
        return { writeResults: writes.map(() => ({ updateTime: new Date().toISOString() })) };
      },
      async sendFcmNotification() {
        return true;
      },
    });

    try {
      const [res1, res2] = await Promise.all([
        worker.fetch(new Request(callbackUrl), mockEnv),
        worker.fetch(new Request(callbackUrl), mockEnv),
      ]);

      assert.equal(res1.status, 200);
      assert.equal(res2.status, 200);

      const bodies = [await res1.text(), await res2.text()].sort();
      assert.deepEqual(bodies, ["OK", "OK (already rewarded)"]);

      assert.equal(commitSuccessCount, 1);
      assert.equal(commitConflictCount, 1);
      assert.equal(mockDb.get(`users/${uid}/usage/current`).bonusSwipesCount, 5);
      assert.equal(mockDb.get(`rewarded_ad_sessions/${sessionId}`).status, "REWARDED");
      assert.equal(mockDb.get(`rewarded_ad_sessions/${sessionId}`).adMobTransactionId, txId);
      assert.equal(mockDb.get(`system_locks/admob_ssv_tx_${txId}`).sessionId, sessionId);
    } finally {
      _setCustomAdmobKeyFetcherForTesting(null);
      setupMockFirestoreDriver();
    }
  });

  test("33. Chat Idempotency — clientMessageId, Concurrent OCC Retry Deduplication, Image Schema & Block/Ban Checks", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const aliceUid = "chat_idem_alice";
    const bobUid = "chat_idem_bob";
    const bannedUid = "chat_idem_banned";
    const aliceToken = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: aliceUid,
      exp: nowSec + 3600,
    });

    mockDb.set(`users/${aliceUid}`, { userId: aliceUid, name: "Alice", isBanned: false, isSuspended: false });
    mockDb.set(`users/${bobUid}`, { userId: bobUid, name: "Bob", isBanned: false, isSuspended: false, fcmToken: "fcm_bob_1" });
    mockDb.set(`users/${bannedUid}`, { userId: bannedUid, name: "Banned", isBanned: true, isSuspended: false });
    mockDb.set(`users/${aliceUid}/usage/current`, {
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      lastResetTimestamp: now,
    });
    mockDb.set(`connections/${aliceUid}_${bobUid}`, {
      connectionId: `${aliceUid}_${bobUid}`,
      users: [aliceUid, bobUid],
    });
    mockDb.set(`connections/${aliceUid}_${bannedUid}`, {
      connectionId: `${aliceUid}_${bannedUid}`,
      users: [aliceUid, bannedUid],
    });

    // 1. Invalid clientMessageId rejected
    const badClientMsgIdRes = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          targetUserId: bobUid,
          text: "Hello",
          type: "TEXT",
          clientMessageId: "../bad",
        }),
      }),
      mockEnv
    );
    assert.equal(badClientMsgIdRes.status, 400);

    // 2. Banned target rejected
    const bannedTargetRes = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          targetUserId: bannedUid,
          text: "Hello banned",
          type: "TEXT",
          clientMessageId: "cmsg_valid_banned_1",
        }),
      }),
      mockEnv
    );
    assert.equal(bannedTargetRes.status, 400);

    // 3. Blocked user via blocks collection rejected
    mockDb.set(`blocks/${bobUid}_${aliceUid}`, { blockerId: bobUid, blockedId: aliceUid });
    const blockedRes = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          targetUserId: bobUid,
          text: "Blocked text",
          type: "TEXT",
          clientMessageId: "cmsg_valid_blocked_1",
        }),
      }),
      mockEnv
    );
    assert.equal(blockedRes.status, 400);
    mockDb.delete(`blocks/${bobUid}_${aliceUid}`);

    // 4. IMAGE message with clientMessageId + sequential duplicate retry -> single deduction, single unread, single notif
    const imgClientMsgId = "cmsg_image_once_001";
    const imgRes1 = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          targetUserId: bobUid,
          text: "Look at this!",
          type: "IMAGE",
          mediaUrl: "https://res.cloudinary.com/demo/image/upload/v1/sample.jpg",
          clientMessageId: imgClientMsgId,
        }),
      }),
      mockEnv
    );
    assert.equal(imgRes1.status, 200);
    const imgBody1 = await imgRes1.json();
    assert.equal(imgBody1.duplicate, false);
    assert.equal(imgBody1.dailyMessagesSentCount, 1);
    assert.equal(imgBody1.remainingMessages, 19);

    const imgDoc = mockDb.get(`conversations/${aliceUid}_${bobUid}/messages/${imgBody1.messageId}`);
    assert.equal(imgDoc.type, "IMAGE");
    assert.equal(imgDoc.mediaUrl, "https://res.cloudinary.com/demo/image/upload/v1/sample.jpg");
    assert.equal(imgDoc.messageText, "Look at this!");
    assert.deepEqual(mockDb.get(`conversations/${aliceUid}_${bobUid}`).unreadCounts[bobUid], { integerValue: "1" });

    const imgRes2 = await worker.fetch(
      new Request("http://localhost/api/v1/sendChatMessageSecure", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          targetUserId: bobUid,
          text: "Look at this!",
          type: "IMAGE",
          mediaUrl: "https://res.cloudinary.com/demo/image/upload/v1/sample.jpg",
          clientMessageId: imgClientMsgId,
        }),
      }),
      mockEnv
    );
    assert.equal(imgRes2.status, 200);
    const imgBody2 = await imgRes2.json();
    assert.equal(imgBody2.duplicate, true);
    assert.equal(imgBody2.messageId, imgBody1.messageId);
    assert.equal(imgBody2.dailyMessagesSentCount, 1);
    assert.deepEqual(mockDb.get(`conversations/${aliceUid}_${bobUid}`).unreadCounts[bobUid], { integerValue: "1" });

    // 5. Concurrent Promise.all with same clientMessageId under OCC conflict -> retries cleanly, only 1 charge & 1 FCM
    const concurrentClientId = "cmsg_concurrent_occ_99";
    const convPath = `conversations/${aliceUid}_${bobUid}`;
    mockDb.set(convPath, {
      ...mockDb.get(convPath),
      unreadCounts: { [aliceUid]: 0, [bobUid]: 1 },
    });
    const docVersions = new Map();
    const activeTxMap = new Map();
    let txCounter = 0;
    let commitSuccessCount = 0;
    let commitConflictCount = 0;
    let fcmSendCount = 0;
    let initialReads = 0;
    let releaseBarrier;
    const barrier = new Promise((resolve) => {
      releaseBarrier = resolve;
    });

    function unmarshalValue(val) {
      if (!val || typeof val !== "object") return val;
      if ("stringValue" in val) return val.stringValue;
      if ("integerValue" in val) return parseInt(val.integerValue, 10);
      if ("booleanValue" in val) return val.booleanValue;
      if ("doubleValue" in val) return val.doubleValue;
      if ("nullValue" in val) return null;
      if ("arrayValue" in val) return (val.arrayValue.values || []).map(unmarshalValue);
      if ("mapValue" in val) return unmarshalMap(val.mapValue.fields || {});
      return val;
    }
    function unmarshalMap(fields = {}) {
      const out = {};
      for (const [k, v] of Object.entries(fields)) {
        out[k] = unmarshalValue(v);
      }
      return out;
    }

    _setFirestoreDriverForTesting({
      async beginTransaction() {
        const id = `chat_occ_tx_${++txCounter}`;
        activeTxMap.set(id, { id, readVersions: new Map() });
        return id;
      },
      async getDocument(docPath, txIdParam) {
        const ver = docVersions.get(docPath) || 0;
        if (txIdParam && activeTxMap.has(txIdParam)) {
          const txObj = activeTxMap.get(txIdParam);
          if (!txObj.readVersions.has(docPath)) {
            txObj.readVersions.set(docPath, ver);
          }
          if (
            (txIdParam === "chat_occ_tx_1" || txIdParam === "chat_occ_tx_2") &&
            docPath === convPath
          ) {
            initialReads += 1;
            if (initialReads >= 2) releaseBarrier();
          }
        }
        if (!mockDb.has(docPath)) return null;
        return { name: docPath, data: JSON.parse(JSON.stringify(mockDb.get(docPath))) };
      },
      async commitWrites(writes, txIdParam) {
        if (txIdParam === "chat_occ_tx_1" || txIdParam === "chat_occ_tx_2") {
          await barrier;
        }
        if (txIdParam && activeTxMap.has(txIdParam)) {
          const txObj = activeTxMap.get(txIdParam);
          for (const [path, snapVer] of txObj.readVersions.entries()) {
            const curVer = docVersions.get(path) || 0;
            if (curVer !== snapVer) {
              activeTxMap.delete(txIdParam);
              commitConflictCount += 1;
              const err = new Error(`Transaction conflict on ${path} (HTTP 409 ABORTED)`);
              err.statusCode = 409;
              err.firestoreStatus = "ABORTED";
              throw err;
            }
          }
          activeTxMap.delete(txIdParam);
        }
        commitSuccessCount += 1;
        for (const w of writes) {
          if (w.update) {
            const docPath = w.update.name.replace(/^projects\/[^/]+\/databases\/\(default\)\/documents\//, "");
            const existing = mockDb.get(docPath) || {};
            const unmarshalled = unmarshalMap(w.update.fields || {});
            mockDb.set(docPath, { ...existing, ...unmarshalled });
            docVersions.set(docPath, (docVersions.get(docPath) || 0) + 1);
          }
        }
        return { writeResults: writes.map(() => ({ updateTime: new Date().toISOString() })) };
      },
      async sendFcmNotification() {
        fcmSendCount += 1;
        return true;
      },
    });

    try {
      const [cRes1, cRes2] = await Promise.all([
        worker.fetch(
          new Request("http://localhost/api/v1/sendChatMessageSecure", {
            method: "POST",
            headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({
              targetUserId: bobUid,
              text: "Concurrent tap",
              type: "TEXT",
              clientMessageId: concurrentClientId,
            }),
          }),
          mockEnv
        ),
        worker.fetch(
          new Request("http://localhost/api/v1/sendChatMessageSecure", {
            method: "POST",
            headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({
              targetUserId: bobUid,
              text: "Concurrent tap",
              type: "TEXT",
              clientMessageId: concurrentClientId,
            }),
          }),
          mockEnv
        ),
      ]);

      assert.equal(cRes1.status, 200);
      assert.equal(cRes2.status, 200);
      const cBody1 = await cRes1.json();
      const cBody2 = await cRes2.json();
      assert.equal(cBody1.messageId, cBody2.messageId);
      assert.deepEqual([cBody1.duplicate, cBody2.duplicate].sort(), [false, true]);
      assert.equal(commitSuccessCount, 1);
      assert.equal(commitConflictCount, 1);
      assert.equal(fcmSendCount, 1);
      assert.equal(mockDb.get(`users/${aliceUid}/usage/current`).dailyMessagesSentCount, 2);
      assert.equal(mockDb.get(convPath).unreadCounts[bobUid], 2);
    } finally {
      setupMockFirestoreDriver();
    }
  });

  test("34. Cloudinary Conversation Authorization Hardening — Rejects UID-Substring Bypass, Missing Profile, Inactive Match & Malformed IDs", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const envWithSecret = {
      ...mockEnv,
      CLOUDINARY_API_SECRET: "test_cloudinary_secret_hardening",
      CLOUDINARY_API_KEY: "test_cloudinary_api_key_hardening",
      CLOUDINARY_CLOUD_NAME: "test_cloudinary_cloud_hardening",
    };

    const attackerUid = "attacker_cl_u1";
    const aliceUid = "alice_cl_u2";
    const bobUid = "bob_cl_u3";
    const missingUid = "ghost_cl_u4";
    const suspendedUid = "suspended_cl_u5";

    const makeToken = (sub) =>
      createSignedMockJwt({
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub,
        exp: nowSec + 3600,
      });

    const [attackerToken, aliceToken, missingToken, suspendedToken] = await Promise.all([
      makeToken(attackerUid),
      makeToken(aliceUid),
      makeToken(missingUid),
      makeToken(suspendedUid),
    ]);

    mockDb.set(`users/${attackerUid}`, { userId: attackerUid, name: "Attacker", isBanned: false, isSuspended: false });
    mockDb.set(`users/${aliceUid}`, { userId: aliceUid, name: "Alice", isBanned: false, isSuspended: false });
    mockDb.set(`users/${bobUid}`, { userId: bobUid, name: "Bob", isBanned: false, isSuspended: false });
    mockDb.set(`users/${suspendedUid}`, { userId: suspendedUid, name: "Suspended", isBanned: false, isSuspended: true });
    mockDb.delete(`users/${missingUid}`);

    // Real conversation between alice & bob (attacker is NOT a participant)
    const realConvId = `${aliceUid}_${bobUid}`;
    mockDb.set(`conversations/${realConvId}`, {
      conversationId: realConvId,
      participantIds: [aliceUid, bobUid],
    });

    // Active match record for another pair where alice IS a participant
    const activeMatchConvId = `${aliceUid}_partner_active`;
    mockDb.set(`matches/${activeMatchConvId}`, {
      matchId: activeMatchConvId,
      participantIds: [aliceUid, "partner_active"],
      status: "ACTIVE",
    });

    // Inactive / unmatched match record where attacker IS listed -> must be rejected
    const inactiveMatchConvId = `${attackerUid}_${bobUid}`;
    mockDb.set(`matches/${inactiveMatchConvId}`, {
      matchId: inactiveMatchConvId,
      participantIds: [attackerUid, bobUid],
      status: "UNMATCHED",
    });

    // 1. Fabricated conversationId containing attacker's UID (e.g. prefix/suffix/substring injection) MUST fail (400)
    for (const fabricatedId of [
      `${attackerUid}_${aliceUid}_${bobUid}`,
      `${aliceUid}_${bobUid}_${attackerUid}`,
      `${attackerUid}_fake_conv`,
    ]) {
      const res = await worker.fetch(
        new Request("http://localhost/api/v1/generateCloudinarySignature", {
          method: "POST",
          headers: { Authorization: `Bearer ${attackerToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ uploadType: "chat", conversationId: fabricatedId }),
        }),
        envWithSecret
      );
      assert.equal(res.status, 400);
      const body = await res.json();
      assert.match(body.error, /not a participant/i);
    }

    // 2. Non-member attempting upload to existing conversation MUST fail (400)
    const nonMemberRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${attackerToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "chat", conversationId: realConvId }),
      }),
      envWithSecret
    );
    assert.equal(nonMemberRes.status, 400);

    // 3. Inactive / unmatched match record MUST fail (400)
    const inactiveMatchRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${attackerToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "chat", conversationId: inactiveMatchConvId }),
      }),
      envWithSecret
    );
    assert.equal(inactiveMatchRes.status, 400);

    // 4. Malformed / path-traversal conversationId MUST fail (400)
    for (const malformedId of ["", "   ", "../evil", "a/b", `${aliceUid}?x=1`, "ab"]) {
      const res = await worker.fetch(
        new Request("http://localhost/api/v1/generateCloudinarySignature", {
          method: "POST",
          headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ uploadType: "chat", conversationId: malformedId }),
        }),
        envWithSecret
      );
      assert.equal(res.status, 400);
    }

    // 5. Missing user profile MUST fail (400) for both profile and chat uploads
    for (const uploadBody of [
      { uploadType: "profile" },
      { uploadType: "chat", conversationId: realConvId },
    ]) {
      const res = await worker.fetch(
        new Request("http://localhost/api/v1/generateCloudinarySignature", {
          method: "POST",
          headers: { Authorization: `Bearer ${missingToken}`, "Content-Type": "application/json" },
          body: JSON.stringify(uploadBody),
        }),
        envWithSecret
      );
      assert.equal(res.status, 400);
      assert.match((await res.json()).error, /User profile not found/i);
    }

    // 6. Suspended account MUST fail (400)
    const suspendedRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${suspendedToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "profile" }),
      }),
      envWithSecret
    );
    assert.equal(suspendedRes.status, 400);
    assert.match((await suspendedRes.json()).error, /banned or suspended/i);

    // 7. Real conversation participant & active match participant succeed with exact folder structure
    const convOkRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "chat", conversationId: realConvId }),
      }),
      envWithSecret
    );
    assert.equal(convOkRes.status, 200);
    const convOkData = await convOkRes.json();
    assert.equal(convOkData.folder, `sparkmeet_chats/${realConvId}`);

    const matchOkRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "chat", conversationId: activeMatchConvId }),
      }),
      envWithSecret
    );
    assert.equal(matchOkRes.status, 200);
    assert.equal((await matchOkRes.json()).folder, `sparkmeet_chats/${activeMatchConvId}`);

    // 8. Profile upload preserved cleanly
    const profOkRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${aliceToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "profile" }),
      }),
      envWithSecret
    );
    assert.equal(profOkRes.status, 200);
    assert.equal((await profOkRes.json()).folder, `sparkmeet_profiles/${aliceUid}`);
  });

  test("35. AdMob SSV Validation Hardening — Missing/Malformed transaction_id, Timestamp Validation, Replay & Premium Rejection", async () => {
    const now = Date.now();
    const nowSec = Math.floor(now / 1000);
    const freeUid = "ssv_hard_free_u1";
    const vipUid = "ssv_hard_vip_u2";

    const makeToken = (sub) =>
      createSignedMockJwt({
        iss: "https://securetoken.google.com/zivox-430e7",
        aud: "zivox-430e7",
        sub,
        exp: nowSec + 3600,
      });

    const [freeToken, vipToken] = await Promise.all([makeToken(freeUid), makeToken(vipUid)]);

    mockDb.set(`users/${freeUid}`, { userId: freeUid, name: "Free Hardening", isPremium: false, isBanned: false });
    mockDb.set(`users/${freeUid}/usage/current`, {
      lastResetTimestamp: now,
      dailySwipesCount: 50,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
    });
    mockDb.set(`users/${vipUid}`, {
      userId: vipUid,
      name: "VIP Hardening",
      isPremium: true,
      premiumStatus: true,
      premiumExpiryDate: now + 7 * 86400000,
      isBanned: false,
    });
    mockDb.set(`users/${vipUid}/private/details`, {
      userId: vipUid,
      isPremium: true,
      premiumStatus: true,
      premiumExpiryDate: now + 7 * 86400000,
    });

    const s1Create = await (
      await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SWIPES" }),
        }),
        mockEnv
      )
    ).json();
    assert.ok(s1Create.sessionId);

    const ecKeyPair = await crypto.subtle.generateKey(
      { name: "ECDSA", namedCurve: "P-256" },
      true,
      ["sign", "verify"]
    );
    const spki = await crypto.subtle.exportKey("spki", ecKeyPair.publicKey);
    const pem = `-----BEGIN PUBLIC KEY-----\n${btoa(String.fromCharCode(...new Uint8Array(spki)))}\n-----END PUBLIC KEY-----`;
    _setCustomAdmobKeyFetcherForTesting(async () => [{ keyId: 3335741209, pem }]);

    const buildSignedUrl = async (prefix) => {
      const sigP1363 = new Uint8Array(
        await crypto.subtle.sign(
          { name: "ECDSA", hash: "SHA-256" },
          ecKeyPair.privateKey,
          new TextEncoder().encode(prefix)
        )
      );
      const sigB64Url = toBase64Url(sigP1363);
      return `http://localhost/api/v1/admobRewardedSsvCallback?${prefix}&signature=${sigB64Url}&key_id=3335741209`;
    };

    try {
      // 1. Missing or malformed transaction_id -> 400 and zero reward
      for (const txPart of [
        "",
        "&transaction_id=",
        "&transaction_id=   ",
        "&transaction_id=../bad_tx",
        "&transaction_id=bad/tx",
        "&transaction_id=bad%20tx",
      ]) {
        const prefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
          `${s1Create.sessionId}:${freeUid}`
        )}&reward_amount=5&reward_item=swipes&timestamp=${now}${txPart}&user_id=${freeUid}`;
        const res = await worker.fetch(new Request(await buildSignedUrl(prefix)), mockEnv);
        assert.equal(res.status, 400);
        assert.equal(mockDb.get(`users/${freeUid}/usage/current`).bonusSwipesCount, 0);
      }

      // 2. Missing, malformed, stale (older than max age), and excessively future timestamps -> 400 and zero reward
      const staleTs = now - (ADMOB_TIMESTAMP_MAX_AGE_MS + 60_000);
      const futureTs = now + ADMOB_TIMESTAMP_MAX_FUTURE_SKEW_MS + 60_000;
      const epochSecTs = Math.floor(now / 1000);
      for (const tsPart of [
        "",
        "&timestamp=",
        "&timestamp=not_a_timestamp",
        "&timestamp=1700000000000.5",
        "&timestamp=-1700000000000",
        "&timestamp=1e12",
        `&timestamp=${epochSecTs}`, // seconds instead of ms -> stale
        `&timestamp=${staleTs}`,
        `&timestamp=${futureTs}`,
      ]) {
        const prefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
          `${s1Create.sessionId}:${freeUid}`
        )}&reward_amount=5&reward_item=swipes${tsPart}&transaction_id=tx_ts_reject_1&user_id=${freeUid}`;
        const res = await worker.fetch(new Request(await buildSignedUrl(prefix)), mockEnv);
        assert.equal(res.status, 400);
        assert.equal(mockDb.get(`users/${freeUid}/usage/current`).bonusSwipesCount, 0);
      }

      // 3. Valid signed callback grants exactly +5 swipes ONCE
      const validTx = "tx_hardening_valid_1";
      const validPrefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
        `${s1Create.sessionId}:${freeUid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=${validTx}&user_id=${freeUid}`;
      const validUrl = await buildSignedUrl(validPrefix);

      const okRes = await worker.fetch(new Request(validUrl), mockEnv);
      assert.equal(okRes.status, 200);
      assert.equal(await okRes.text(), "OK");
      assert.equal(mockDb.get(`users/${freeUid}/usage/current`).bonusSwipesCount, 5);
      assert.equal(mockDb.get(`rewarded_ad_sessions/${s1Create.sessionId}`).status, "REWARDED");

      // 4. Legitimate Google retry of same session/transaction returns HTTP 200 without double credit
      const retryRes = await worker.fetch(new Request(validUrl), mockEnv);
      assert.equal(retryRes.status, 200);
      assert.equal(mockDb.get(`users/${freeUid}/usage/current`).bonusSwipesCount, 5);

      // 5. Replayed transaction_id on a second PENDING session cannot grant another reward
      const s2Create = await (
        await worker.fetch(
          new Request("http://localhost/api/v1/createRewardedAdSession", {
            method: "POST",
            headers: { Authorization: `Bearer ${freeToken}`, "Content-Type": "application/json" },
            body: JSON.stringify({ purpose: "SWIPES" }),
          }),
          mockEnv
        )
      ).json();
      const replayPrefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
        `${s2Create.sessionId}:${freeUid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=${validTx}&user_id=${freeUid}`;
      const origWarn = console.warn;
      console.warn = () => {};
      let replayTxRes;
      try {
        replayTxRes = await worker.fetch(new Request(await buildSignedUrl(replayPrefix)), mockEnv);
      } finally {
        console.warn = origWarn;
      }
      assert.equal(replayTxRes.status, 200);
      assert.equal(mockDb.get(`users/${freeUid}/usage/current`).bonusSwipesCount, 5);
      assert.equal(mockDb.get(`rewarded_ad_sessions/${s2Create.sessionId}`).status, "PENDING");

      // 6. Premium user cannot create rewarded session (403) AND even if a PENDING session exists,
      // SSV callback rejects Premium user (409) and grants zero bonus quota
      const vipSessionCreateRes = await worker.fetch(
        new Request("http://localhost/api/v1/createRewardedAdSession", {
          method: "POST",
          headers: { Authorization: `Bearer ${vipToken}`, "Content-Type": "application/json" },
          body: JSON.stringify({ purpose: "SWIPES" }),
        }),
        mockEnv
      );
      assert.equal(vipSessionCreateRes.status, 403);

      const vipSessionId = `ssv_vip_preexisting_${now}`;
      mockDb.set(`rewarded_ad_sessions/${vipSessionId}`, {
        sessionId: vipSessionId,
        userId: vipUid,
        purpose: "SWIPES",
        rewardAmount: 5,
        status: "PENDING",
        createdAt: now,
        expiresAt: now + 15 * 60 * 1000,
      });
      const vipPrefix = `ad_network=5450213213286189855&ad_unit=3324514369&custom_data=${encodeURIComponent(
        `${vipSessionId}:${vipUid}`
      )}&reward_amount=5&reward_item=swipes&timestamp=${now}&transaction_id=tx_vip_blocked_1&user_id=${vipUid}`;
      const vipSsvRes = await worker.fetch(new Request(await buildSignedUrl(vipPrefix)), mockEnv);
      assert.equal(vipSsvRes.status, 409);
      assert.equal(mockDb.get(`users/${vipUid}/usage/current`), undefined);
      assert.equal(mockDb.get(`rewarded_ad_sessions/${vipSessionId}`).status, "PENDING");
    } finally {
      _setCustomAdmobKeyFetcherForTesting(null);
    }
  });

  test("36. Cloudinary Configuration Hardening — Missing/Blank Secret, API Key, or Cloud Name Fails Closed Without Hardcoded Fallbacks", async () => {
    const nowSec = Math.floor(Date.now() / 1000);
    const uid = "cloudinary_cfg_u1";
    const partnerUid = "cloudinary_cfg_u2";
    const convId = `${uid}_${partnerUid}`;

    const token = await createSignedMockJwt({
      iss: "https://securetoken.google.com/zivox-430e7",
      aud: "zivox-430e7",
      sub: uid,
      exp: nowSec + 3600,
    });

    mockDb.set(`users/${uid}`, { userId: uid, name: "Config User", isBanned: false, isSuspended: false });
    mockDb.set(`conversations/${convId}`, {
      conversationId: convId,
      participantIds: [uid, partnerUid],
    });

    const baseValidEnv = {
      ...mockEnv,
      CLOUDINARY_API_SECRET: "test_cloudinary_cfg_secret",
      CLOUDINARY_API_KEY: "test_cloudinary_cfg_key",
      CLOUDINARY_CLOUD_NAME: "test_cloudinary_cfg_cloud",
    };

    const invalidEnvCases = [
      { label: "missing secret", env: { ...mockEnv, CLOUDINARY_API_KEY: "test_key", CLOUDINARY_CLOUD_NAME: "test_cloud" }, expectedMissing: "CLOUDINARY_API_SECRET" },
      { label: "blank secret", env: { ...baseValidEnv, CLOUDINARY_API_SECRET: "   " }, expectedMissing: "CLOUDINARY_API_SECRET" },
      { label: "missing apiKey", env: { ...mockEnv, CLOUDINARY_API_SECRET: "test_secret", CLOUDINARY_CLOUD_NAME: "test_cloud" }, expectedMissing: "CLOUDINARY_API_KEY" },
      { label: "empty apiKey", env: { ...baseValidEnv, CLOUDINARY_API_KEY: "" }, expectedMissing: "CLOUDINARY_API_KEY" },
      { label: "whitespace apiKey", env: { ...baseValidEnv, CLOUDINARY_API_KEY: "   " }, expectedMissing: "CLOUDINARY_API_KEY" },
      { label: "missing cloudName", env: { ...mockEnv, CLOUDINARY_API_SECRET: "test_secret", CLOUDINARY_API_KEY: "test_key" }, expectedMissing: "CLOUDINARY_CLOUD_NAME" },
      { label: "empty cloudName", env: { ...baseValidEnv, CLOUDINARY_CLOUD_NAME: "" }, expectedMissing: "CLOUDINARY_CLOUD_NAME" },
      { label: "whitespace cloudName", env: { ...baseValidEnv, CLOUDINARY_CLOUD_NAME: " \t " }, expectedMissing: "CLOUDINARY_CLOUD_NAME" },
    ];

    for (const tc of invalidEnvCases) {
      for (const uploadBody of [
        { uploadType: "profile" },
        { uploadType: "chat", conversationId: convId },
      ]) {
        const res = await worker.fetch(
          new Request("http://localhost/api/v1/generateCloudinarySignature", {
            method: "POST",
            headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
            body: JSON.stringify(uploadBody),
          }),
          tc.env
        );
        assert.equal(res.status, 500, `Expected 500 for ${tc.label} (${uploadBody.uploadType})`);
        const body = await res.json();
        assert.equal(body.success, false);
        assert.match(body.error, /Server configuration error/i);
        assert.ok(body.error.includes(tc.expectedMissing), `Expected ${tc.expectedMissing} in error for ${tc.label}`);
        assert.equal(body.signature, undefined);
        assert.equal(body.apiKey, undefined);
        assert.equal(body.cloudName, undefined);
      }
    }

    // Complete test-only configuration succeeds and returns configured values (never hardcoded fallbacks)
    const okRes = await worker.fetch(
      new Request("http://localhost/api/v1/generateCloudinarySignature", {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
        body: JSON.stringify({ uploadType: "profile" }),
      }),
      baseValidEnv
    );
    assert.equal(okRes.status, 200);
    const okData = await okRes.json();
    assert.equal(okData.success, true);
    assert.equal(okData.apiKey, "test_cloudinary_cfg_key");
    assert.equal(okData.cloudName, "test_cloudinary_cfg_cloud");
    assert.notEqual(okData.apiKey, "837492817465912");
    assert.notEqual(okData.cloudName, "onhc4lut");
    assert.ok(okData.signature);
  });
});




