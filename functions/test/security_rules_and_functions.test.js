const { test, describe, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const Module = require("node:module");
const { initializeTestEnvironment, assertSucceeds, assertFails } = require("@firebase/rules-unit-testing");

const PROJECT_ID = "zivox-430e7";
const RULES_PATH = path.resolve(__dirname, "../../firestore.rules");

let testEnv = null;
let forceTransactionError = false;
let forcePrivateReadError = false;
let autoIdCounter = 0;
const authStore = new Map();

let rulesMutex = Promise.resolve();
async function withDisabledRules(fn) {
  const run = async () => {
    let result;
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      result = await fn(ctx.firestore());
    });
    return result;
  };
  const next = rulesMutex.then(run, run);
  rulesMutex = next.then(() => {}, () => {});
  return next;
}

// Wrap the real Firestore Emulator database via @firebase/rules-unit-testing
// so firebase-admin in functions/index.js executes real Firestore Emulator reads,
// writes, batches, and transactions while supporting fault-injection hooks.
function wrapDocRef(docPath) {
  const id = docPath.split("/").pop();
  return {
    id,
    path: docPath,
    collection(subName) {
      return wrapCollectionRef(`${docPath}/${subName}`);
    },
    async get() {
      if (forcePrivateReadError && docPath.endsWith("/private/details")) {
        throw new Error("Simulated Firestore private/details read failure");
      }
      return await withDisabledRules(async (db) => {
        const snap = await db.doc(docPath).get();
        const dataVal = snap.data();
        return {
          exists: Boolean(snap.exists),
          id: snap.id,
          ref: wrapDocRef(docPath),
          data: () => dataVal,
        };
      });
    },
    async set(data, options) {
      return await withDisabledRules(async (db) => {
        const ref = db.doc(docPath);
        if (options) {
          await ref.set(data, options);
        } else {
          await ref.set(data);
        }
      });
    },
    async update(data) {
      return await withDisabledRules(async (db) => {
        await db.doc(docPath).update(data);
      });
    },
    async delete() {
      return await withDisabledRules(async (db) => {
        await db.doc(docPath).delete();
      });
    },
  };
}

function wrapCollectionRef(colPath) {
  return {
    doc(docId) {
      const id = docId || `auto_${Date.now()}_${++autoIdCounter}`;
      return wrapDocRef(`${colPath}/${id}`);
    },
    async add(data) {
      const ref = this.doc();
      await ref.set(data);
      return ref;
    },
    where(field, op, value) {
      return {
        limit(n) {
          return {
            async get() {
              return await withDisabledRules(async (db) => {
                const snap = await db.collection(colPath).where(field, op, value).limit(n).get();
                return {
                  empty: snap.empty,
                  docs: snap.docs.map((d) => {
                    const dataVal = d.data();
                    return {
                      id: d.id,
                      ref: wrapDocRef(`${colPath}/${d.id}`),
                      data: () => dataVal,
                    };
                  }),
                };
              });
            },
          };
        },
      };
    },
  };
}

const emulatorBackedFirestore = {
  collection(name) {
    return wrapCollectionRef(name);
  },
  batch() {
    const ops = [];
    return {
      set(ref, data, options) {
        ops.push({ type: "set", path: ref.path, data, options });
      },
      update(ref, data) {
        ops.push({ type: "update", path: ref.path, data });
      },
      delete(ref) {
        ops.push({ type: "delete", path: ref.path });
      },
      async commit() {
        await withDisabledRules(async (db) => {
          const b = db.batch();
          for (const op of ops) {
            const r = db.doc(op.path);
            if (op.type === "set") {
              if (op.options) b.set(r, op.data, op.options);
              else b.set(r, op.data);
            } else if (op.type === "update") {
              b.update(r, op.data);
            } else if (op.type === "delete") {
              b.delete(r);
            }
          }
          await b.commit();
        });
      },
    };
  },
  async runTransaction(updateFunction) {
    if (forceTransactionError) {
      throw new Error("Simulated Firestore transaction contention failure");
    }
    return await withDisabledRules(async (db) => {
      return await db.runTransaction(async (rawTx) => {
        const wrappedTx = {
          async get(ref) {
            if (forcePrivateReadError && ref.path.endsWith("/private/details")) {
              throw new Error("Simulated Firestore private/details read failure");
            }
            const rawRef = db.doc(ref.path);
            const snap = await rawTx.get(rawRef);
            const dataVal = snap.data();
            return {
              exists: Boolean(snap.exists),
              id: snap.id,
              ref: wrapDocRef(ref.path),
              data: () => dataVal,
            };
          },
          set(ref, data, options) {
            const rawRef = db.doc(ref.path);
            if (options) {
              rawTx.set(rawRef, data, options);
            } else {
              rawTx.set(rawRef, data);
            }
          },
          update(ref, data) {
            const rawRef = db.doc(ref.path);
            rawTx.update(rawRef, data);
          },
          delete(ref) {
            const rawRef = db.doc(ref.path);
            rawTx.delete(rawRef);
          },
        };
        return await updateFunction(wrappedTx);
      });
    });
  },
};

const firestoreFn = () => emulatorBackedFirestore;
firestoreFn.FieldValue = {
  serverTimestamp: () => Date.now(),
  arrayRemove: (...items) => items,
  delete: () => null,
};

class HttpsError extends Error {
  constructor(code, message, details) {
    super(message);
    this.code = code;
    this.details = details;
  }
}

const emulatorAdminBridge = {
  apps: [],
  initializeApp() {
    this.apps.push({ name: "[DEFAULT]" });
    return this.apps[0];
  },
  firestore: firestoreFn,
  auth: () => ({
    getUser: async (uid) =>
      authStore.get(uid) || { uid, email: "", emailVerified: false, customClaims: {} },
    setCustomUserClaims: async (uid, claims) => {
      const u = authStore.get(uid) || { uid };
      authStore.set(uid, { ...u, customClaims: claims });
    },
  }),
  messaging: () => ({
    sendEachForMulticast: async (payload) => ({
      successCount: (payload.tokens || []).length,
      failureCount: 0,
      responses: (payload.tokens || []).map(() => ({ success: true })),
    }),
  }),
};

const crypto = require("node:crypto");

const functionsRuntimeBridge = {
  runWith(runtimeOptions) {
    return {
      https: {
        HttpsError,
        onCall(handler) {
          const fn = (data, context) => handler(data, context);
          fn.run = handler;
          fn._runtimeOptions = runtimeOptions;
          fn.__endpoint = {
            platform: "gcfv1",
            serviceAccountEmail: runtimeOptions?.serviceAccount || null,
            secretEnvironmentVariables: (runtimeOptions?.secrets || []).map((s) => ({
              key: typeof s === "string" ? s : s?.name,
            })),
          };
          return fn;
        },
        onRequest(handler) {
          const fn = (req, res) => handler(req, res);
          fn.run = handler;
          fn._runtimeOptions = runtimeOptions;
          fn.__endpoint = {
            platform: "gcfv1",
            serviceAccountEmail: runtimeOptions?.serviceAccount || null,
            secretEnvironmentVariables: (runtimeOptions?.secrets || []).map((s) => ({
              key: typeof s === "string" ? s : s?.name,
            })),
          };
          return fn;
        },
      },
    };
  },
  https: {
    HttpsError,
    onCall(handler) {
      const fn = (data, context) => handler(data, context);
      fn.run = handler;
      return fn;
    },
    onRequest(handler) {
      const fn = (req, res) => handler(req, res);
      fn.run = handler;
      return fn;
    },
  },
  firestore: {
    document(docPath) {
      return {
        onCreate(handler) {
          const fn = (snap, context) => handler(snap, context);
          fn.run = handler;
          fn._docPath = docPath;
          return fn;
        },
        onWrite(handler) {
          const fn = (change, context) => handler(change, context);
          fn.run = handler;
          fn._docPath = docPath;
          return fn;
        },
      };
    },
  },
};

const originalLoad = Module._load;
Module._load = function (request, parent, isMain) {
  if (request === "firebase-admin") return emulatorAdminBridge;
  if (request === "firebase-functions") return functionsRuntimeBridge;
  return originalLoad.call(this, request, parent, isMain);
};

// Import the actual Cloud Functions module under test
const cloudFunctions = require("../index.js");
const {
  calculateAgeFromDob,
  isLeapYear,
  isUserApproved,
  isUserApprovedOrAdmin,
  hasActivePremiumEntitlement,
  hasValidCanonicalParticipants,
  isPairBlockedInFirestore,
  checkNotificationRateLimit,
  assertCallerIsAdmin,
  processAdMobSsvCallbackRequest,
  _setAdMobPublicKeyFetcherForTesting,
  _setGooglePlayVerifierForTesting,
  _setGooglePlayAuthClientForTesting,
  defaultGooglePlayPurchaseVerifier,
  getGooglePlayAuthClient,
  PLAY_BILLING_RUNTIME_SERVICE_ACCOUNT,
} = cloudFunctions._securityHelpers;

// Generate real ECDSA P-256 (prime256v1) keypairs to test official Google AdMob SSV signature verification
const googleAdMobKeyPair = crypto.generateKeyPairSync("ec", {
  namedCurve: "prime256v1",
  publicKeyEncoding: { type: "spki", format: "pem" },
  privateKeyEncoding: { type: "pkcs8", format: "pem" },
});
const attackerKeyPair = crypto.generateKeyPairSync("ec", {
  namedCurve: "prime256v1",
  publicKeyEncoding: { type: "spki", format: "pem" },
  privateKeyEncoding: { type: "pkcs8", format: "pem" },
});
const TEST_ADMOB_KEY_ID = "3335741209";

function buildSignedAdMobSsvRequest({
  sessionId,
  userId = "alice",
  rewardItem = "reward",
  rewardAmount = "1",
  transactionId = "tx_admob_1001",
  adUnit = "ca-app-pub-5099694882796983/3324514369",
  timestamp = String(Date.now()),
  keyId = TEST_ADMOB_KEY_ID,
  privateKeyPem = googleAdMobKeyPair.privateKey,
  overrideSignature = null,
  omitParams = [],
  customOrderedParams = null,
  rawSignedContentOverride = null,
  rawTailSuffix = "",
  queryOverride = null,
}) {
  const omitSet = new Set(omitParams || []);
  const orderedParams =
    customOrderedParams ||
    [
      ["ad_network", "5450213213286189855"],
      ["ad_unit", adUnit],
      ["custom_data", sessionId],
      ["reward_amount", String(rewardAmount)],
      ["reward_item", rewardItem],
      ["timestamp", String(timestamp)],
      ["transaction_id", transactionId],
      ["user_id", userId],
    ].filter(([k]) => !omitSet.has(k));
  const signedContent =
    rawSignedContentOverride !== null
      ? rawSignedContentOverride
      : orderedParams.map(([k, v]) => `${k}=${v}`).join("&");
  const signer = crypto.createSign("SHA256");
  signer.update(Buffer.from(signedContent, "utf8"));
  signer.end();
  const sigB64Url =
    overrideSignature ||
    signer
      .sign(privateKeyPem)
      .toString("base64")
      .replace(/\+/g, "-")
      .replace(/\//g, "_")
      .replace(/=+$/g, "");

  const fullUrl = `/admobRewardedSsvCallback?${signedContent}&signature=${sigB64Url}&key_id=${keyId}${rawTailSuffix}`;
  const query = Object.fromEntries(orderedParams);
  query.signature = sigB64Url;
  query.key_id = String(keyId);
  if (queryOverride && typeof queryOverride === "object") {
    Object.assign(query, queryOverride);
  }
  return {
    method: "GET",
    url: fullUrl,
    originalUrl: fullUrl,
    query,
  };
}

async function invokeAdMobSsvEndpoint(req) {
  let statusCode = 200;
  let jsonBody = null;
  const res = {
    status(code) {
      statusCode = code;
      return this;
    },
    json(payload) {
      jsonBody = payload;
      return this;
    },
  };
  await cloudFunctions.admobRewardedSsvCallback.run(req, res);
  return { statusCode, body: jsonBody };
}

async function setDocData(docPath, data) {
  await wrapDocRef(docPath).set(data);
}

async function getDocData(docPath) {
  const snap = await wrapDocRef(docPath).get();
  return snap.exists ? snap.data() : undefined;
}

async function deleteDocData(docPath) {
  await wrapDocRef(docPath).delete();
}

describe("SparkMeet Fifth Security Hardening Pass — Firebase Emulator Cloud Functions Integration Suite", () => {
  before(async () => {
    const rules = fs.readFileSync(RULES_PATH, "utf8");
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        rules,
        host: "127.0.0.1",
        port: 8085,
      },
    });
  });

  after(async () => {
    _setGooglePlayVerifierForTesting(null);
    _setAdMobPublicKeyFetcherForTesting(null);
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
    authStore.clear();
    forceTransactionError = false;
    forcePrivateReadError = false;
    autoIdCounter = 0;
    _setGooglePlayVerifierForTesting(null);
    _setAdMobPublicKeyFetcherForTesting(async () => ({
      keys: [
        {
          keyId: Number(TEST_ADMOB_KEY_ID),
          pem: googleAdMobKeyPair.publicKey,
        },
      ],
    }));
    delete process.env.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON;
  });

  // ===========================================================================
  // 1. REAL GOOGLE PLAY PURCHASE VERIFICATION VIA ADC (CRITICAL 1 — TESTS 1 & 2)
  // ===========================================================================
  test("1. Fake purchase tokens cannot activate Premium, and ADC authentication failures fail closed", async () => {
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isPremium: false,
      premiumStatus: false,
    });

    // A: When ADC client fails to obtain an access token, defaultGooglePlayPurchaseVerifier MUST fail closed
    _setGooglePlayAuthClientForTesting({
      getAccessToken: async () => {
        throw new Error("Simulated ADC token acquisition failure");
      },
    });

    await assert.rejects(
      () =>
        defaultGooglePlayPurchaseVerifier({
          packageName: "com.aistudio.sparkmeet.app",
          purchaseToken: "fake_token_adc_test",
        }),
      /Google Application Default Credentials \(ADC\) authentication failed/
    );

    // B: When ADC client returns an empty token, defaultGooglePlayPurchaseVerifier MUST fail closed
    _setGooglePlayAuthClientForTesting({
      getAccessToken: async () => "",
    });

    await assert.rejects(
      () =>
        defaultGooglePlayPurchaseVerifier({
          packageName: "com.aistudio.sparkmeet.app",
          purchaseToken: "fake_token_adc_test",
        }),
      /Google Application Default Credentials \(ADC\) returned an empty access token/
    );

    // Reset ADC client
    _setGooglePlayAuthClientForTesting(null);

    // C: When Google Play Developer API rejects a fake/invalid purchaseToken, Premium is NOT activated
    _setGooglePlayVerifierForTesting(async ({ purchaseToken }) => {
      throw new HttpsError(
        "permission-denied",
        `Google Play rejected purchase token ${purchaseToken} (HTTP 404): Purchase token not found`
      );
    });

    await assert.rejects(
      () =>
        cloudFunctions.verifyAndActivateSubscription.run(
          {
            productId: "monthly",
            subscriptionType: "monthly",
            purchaseToken: "fake_client_purchase_token_1234567890",
            purchaseTime: Date.now(),
            expiryTime: Date.now() + 86400000,
          },
          { auth: { uid: "alice", token: {} } }
        ),
      /Google Play rejected purchase token/
    );

    const aliceAfterFakeToken = await getDocData("users/alice");
    assert.equal(aliceAfterFakeToken.isPremium, false);
    assert.equal(aliceAfterFakeToken.premiumStatus, false);
  });

  test("2. Expired, cancelled, refunded/revoked, wrong-owner, or unknown-product purchases cannot activate Premium; valid purchases activate and prevent token replay", async () => {

    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isPremium: false,
      premiumStatus: false,
    });
    await setDocData("users/bob", {
      userId: "bob",
      verificationStatus: "approved",
      isPremium: false,
      premiumStatus: false,
    });

    const now = Date.now();
    const validFutureExpiry = new Date(now + 30 * 24 * 60 * 60 * 1000).toISOString();
    const pastExpiry = new Date(now - 60 * 1000).toISOString();

    // Case A: Ownership mismatch (obfuscatedExternalAccountId !== caller uid) is rejected
    _setGooglePlayVerifierForTesting(async () => ({
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      externalAccountIdentifiers: { obfuscatedExternalAccountId: "someone_else" },
      lineItems: [{ productId: "monthly", expiryTime: validFutureExpiry }],
    }));

    await assert.rejects(
      () =>
        cloudFunctions.verifyAndActivateSubscription.run(
          { purchaseToken: "tok_wrong_owner_1234567890", productId: "monthly" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Purchase ownership verification failed: obfuscatedExternalAccountId does not match authenticated user/
    );
    assert.equal((await getDocData("users/alice")).isPremium, false);

    // Case B: Expired subscription (even if client passes a future expiryTime in request payload!) is rejected
    _setGooglePlayVerifierForTesting(async () => ({
      subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      externalAccountIdentifiers: { obfuscatedExternalAccountId: "alice" },
      lineItems: [{ productId: "monthly", expiryTime: pastExpiry }],
    }));

    await assert.rejects(
      () =>
        cloudFunctions.verifyAndActivateSubscription.run(
          {
            purchaseToken: "tok_expired_1234567890",
            productId: "monthly",
            expiryTime: now + 999999999, // Spoofed client expiryTime ignored
          },
          { auth: { uid: "alice", token: {} } }
        ),
      /Subscription cannot be activated/
    );
    assert.equal((await getDocData("users/alice")).isPremium, false);

    // Case C: Cancelled / Revoked / Refunded subscription is rejected
    _setGooglePlayVerifierForTesting(async () => ({
      subscriptionState: "SUBSCRIPTION_STATE_REVOKED",
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      externalAccountIdentifiers: { obfuscatedExternalAccountId: "alice" },
      lineItems: [{ productId: "monthly", expiryTime: pastExpiry }],
    }));

    await assert.rejects(
      () =>
        cloudFunctions.verifyAndActivateSubscription.run(
          { purchaseToken: "tok_revoked_1234567890", productId: "monthly" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Subscription cannot be activated/
    );
    assert.equal((await getDocData("users/alice")).isPremium, false);

    // Case D: Valid Google Play response activates Premium using server-authoritative tier & expiry (ignoring client spoofed tier)
    const validToken = "tok_verified_google_play_1234567890";
    _setGooglePlayVerifierForTesting(async () => ({
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      startTime: new Date(now).toISOString(),
      externalAccountIdentifiers: { obfuscatedExternalAccountId: "alice" },
      lineItems: [
        {
          productId: "monthly",
          expiryTime: validFutureExpiry,
          autoRenewingPlan: { autoRenewEnabled: true },
        },
      ],
    }));

    const activated = await cloudFunctions.verifyAndActivateSubscription.run(
      {
        purchaseToken: validToken,
        productId: "premiumyearly", // Client attempts to claim yearly for a monthly purchase
        subscriptionType: "premiumyearly",
      },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(activated.success, true);
    assert.equal(activated.status, "active");
    assert.equal(activated.productId, "monthly");
    assert.equal(activated.subscriptionType, "monthly");

    const aliceDoc = await getDocData("users/alice");
    assert.equal(aliceDoc.isPremium, true);
    assert.equal(aliceDoc.premiumType, "monthly");

    // Case E: Replay of Alice's valid purchaseToken by Bob is rejected
    _setGooglePlayVerifierForTesting(async () => ({
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
      startTime: new Date(now).toISOString(),
      externalAccountIdentifiers: { obfuscatedExternalAccountId: "bob" },
      lineItems: [{ productId: "monthly", expiryTime: validFutureExpiry }],
    }));

    await assert.rejects(
      () =>
        cloudFunctions.verifyAndActivateSubscription.run(
          { purchaseToken: validToken, productId: "monthly" },
          { auth: { uid: "bob", token: {} } }
        ),
      /Purchase token is already bound to another account/
    );
    assert.equal((await getDocData("users/bob")).isPremium, false);
  });

  // ===========================================================================
  // 2. PRODUCTION ADMOB SERVER-SIDE VERIFICATION (SSV) & PROTECTED BOOST
  // ===========================================================================
  test("3 & 4. AdMob SSV Second & Third Review: Static AdMob Console reward config, user_id/ad_unit/timestamp checks, expired session persistence, duplicate tx, delayed callback in grace window, and valid SSV reward", async () => {
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      lastResetTimestamp: Date.now(),
    });
    await setDocData("users/bob", {
      userId: "bob",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      bonusSwipesCount: 0,
    });

    // A. Fake client callback / legacy client-triggered reward calls are strictly disabled
    await assert.rejects(
      () =>
        cloudFunctions.recordUserUsageAction.run(
          { action: "GRANT_REWARDED_AD_BONUS", rewardSwipes: 100 },
          { auth: { uid: "alice", token: {} } }
        ),
      /Unrestricted GRANT_REWARDED_AD_BONUS is disabled/
    );
    await assert.rejects(
      () =>
        cloudFunctions.issueRewardedAdToken.run(
          { purpose: "SWIPES" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Direct reward token issuance \(issueRewardedAdToken\) is disabled/
    );
    await assert.rejects(
      () =>
        cloudFunctions.claimRewardedAdBonus.run(
          { rewardToken: "rwd_fake", signature: "sig_fake", purpose: "SWIPES" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Client-triggered reward claiming \(claimRewardedAdBonus\) is disabled/
    );
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // B. Create a genuine server-side PENDING session via createRewardedAdSession (grants 0 rewards!)
    const session = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "SWIPES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(session.success, true);
    assert.equal(session.status, "PENDING");
    assert.equal(session.userId, "alice");
    assert.equal(session.purpose, "SWIPES");
    assert.match(session.sessionId, /^ssv_[a-f0-9]{48}$/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // Client polling getRewardedAdSessionStatus before SSV callback sees PENDING (success: false, 0 swipes)
    const pendingStatus = await cloudFunctions.getRewardedAdSessionStatus.run(
      { sessionId: session.sessionId },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(pendingStatus.status, "PENDING");
    assert.equal(pendingStatus.success, false);
    assert.equal(pendingStatus.bonusSwipesCount, 0);

    // Another user (Bob) cannot read Alice's session status
    await assert.rejects(
      () =>
        cloudFunctions.getRewardedAdSessionStatus.run(
          { sessionId: session.sessionId },
          { auth: { uid: "bob", token: {} } }
        ),
      /Rewarded ad session ownership mismatch/
    );

    // C. Invalid SSV ECDSA signature (signed by attacker's private key) is rejected (HTTP 401)
    const badSigReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_bad_sig_001",
      privateKeyPem: attackerKeyPair.privateKey,
    });
    const badSigRes = await invokeAdMobSsvEndpoint(badSigReq);
    assert.equal(badSigRes.statusCode, 401);
    assert.match(badSigRes.body.error, /Invalid AdMob SSV ECDSA signature/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // D1. Missing user_id in SSV callback is rejected (HTTP 400)
    const missingUidReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_missing_uid_002a",
      omitParams: ["user_id"],
    });
    const missingUidRes = await invokeAdMobSsvEndpoint(missingUidReq);
    assert.equal(missingUidRes.statusCode, 400);
    assert.match(missingUidRes.body.error, /Missing or empty required AdMob SSV callback parameter 'user_id'/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // D2. Wrong user_id in SSV callback (user_id=bob for Alice's session) is rejected (HTTP 403)
    const wrongUidReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "bob",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_wrong_uid_002b",
    });
    const wrongUidRes = await invokeAdMobSsvEndpoint(wrongUidReq);
    assert.equal(wrongUidRes.statusCode, 403);
    assert.match(wrongUidRes.body.error, /user_id does not match session owner UID/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // E1. Wrong ad_unit in SSV callback (unallowlisted unit or bare numeric ID) is rejected (HTTP 403)
    const wrongAdUnitReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      adUnit: "ca-app-pub-9999999999999999/1111111111",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_wrong_adunit_003a",
    });
    const wrongAdUnitRes = await invokeAdMobSsvEndpoint(wrongAdUnitReq);
    assert.equal(wrongAdUnitRes.statusCode, 403);
    assert.match(wrongAdUnitRes.body.error, /Unauthorized AdMob ad_unit/);

    const bareAdUnitReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      adUnit: "3324514369",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_bare_adunit_003b",
    });
    const bareAdUnitRes = await invokeAdMobSsvEndpoint(bareAdUnitReq);
    assert.equal(bareAdUnitRes.statusCode, 403);
    assert.match(bareAdUnitRes.body.error, /Unauthorized AdMob ad_unit/);

    // E2. Wrong reward_amount in SSV callback (reward_amount=9999 or reward_amount=5 instead of static AdMob Console amount 1) is rejected (HTTP 400)
    const wrongAmountReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "9999",
      transactionId: "tx_wrong_amount_003c",
    });
    const wrongAmountRes = await invokeAdMobSsvEndpoint(wrongAmountReq);
    assert.equal(wrongAmountRes.statusCode, 400);
    assert.match(wrongAmountRes.body.error, /reward_amount '9999' does not match configured reward_amount '1'/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // E3. Wrong reward_item in SSV callback (reward_item=COINS instead of static AdMob Console reward_item 'reward') is rejected (HTTP 400)
    const wrongPurposeReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "COINS",
      rewardAmount: "1",
      transactionId: "tx_wrong_purpose_003d",
    });
    const wrongPurposeRes = await invokeAdMobSsvEndpoint(wrongPurposeReq);
    assert.equal(wrongPurposeRes.statusCode, 400);
    assert.match(wrongPurposeRes.body.error, /reward_item 'COINS' does not match configured reward_item 'reward'/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // E4. Invalid, stale, and future timestamps are rejected (HTTP 400)
    const nonNumericTsReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      timestamp: "not_a_timestamp",
      transactionId: "tx_bad_ts_003e",
    });
    const nonNumericTsRes = await invokeAdMobSsvEndpoint(nonNumericTsReq);
    assert.equal(nonNumericTsRes.statusCode, 400);
    assert.match(nonNumericTsRes.body.error, /Invalid AdMob SSV timestamp/);

    const staleTsReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      timestamp: String(Date.now() - 10 * 60 * 1000), // 10 minutes before session.createdAt
      transactionId: "tx_stale_ts_003f",
    });
    const staleTsRes = await invokeAdMobSsvEndpoint(staleTsReq);
    assert.equal(staleTsRes.statusCode, 400);
    assert.match(staleTsRes.body.error, /reward event timestamp predates session creation/);

    const futureTsReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      timestamp: String(Date.now() + 5 * 60 * 1000), // 5 minutes in the future
      transactionId: "tx_future_ts_003g",
    });
    const futureTsRes = await invokeAdMobSsvEndpoint(futureTsReq);
    assert.equal(futureTsRes.statusCode, 400);
    assert.match(futureTsRes.body.error, /timestamp is in the future/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // F. Network failure when fetching Google AdMob verifier keys fails closed (HTTP 503)
    _setAdMobPublicKeyFetcherForTesting(async () => {
      throw new Error("Simulated gstatic.com network timeout");
    });
    const netFailReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_net_fail_004",
    });
    const netFailRes = await invokeAdMobSsvEndpoint(netFailReq);
    assert.equal(netFailRes.statusCode, 503);
    assert.match(netFailRes.body.error, /Unable to fetch Google AdMob SSV verifier public keys.*Failing closed/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 0);

    // Restore valid Google AdMob verifier public key fetcher
    _setAdMobPublicKeyFetcherForTesting(async () => ({
      keys: [{ keyId: Number(TEST_ADMOB_KEY_ID), pem: googleAdMobKeyPair.publicKey }],
    }));

    // G. Valid verified AdMob SSV callback with static AdMob Console reward_item="reward", reward_amount="1"
    //    grants the fixed server-defined entitlement for session.purpose="SWIPES" (+5 swipes)
    const validSsvReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      adUnit: "ca-app-pub-5099694882796983/3324514369",
      rewardItem: "reward",
      rewardAmount: "1",
      timestamp: String(Date.now()),
      transactionId: "tx_valid_ssv_005",
    });
    const validSsvRes = await invokeAdMobSsvEndpoint(validSsvReq);
    assert.equal(validSsvRes.statusCode, 200);
    assert.equal(validSsvRes.body.success, true);
    assert.equal(validSsvRes.body.status, "GRANTED");
    assert.equal(validSsvRes.body.grantedSwipes, 5);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 5);

    // Client refreshing via getRewardedAdSessionStatus now observes GRANTED and updated bonusSwipesCount = 5
    const grantedStatus = await cloudFunctions.getRewardedAdSessionStatus.run(
      { sessionId: session.sessionId },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(grantedStatus.status, "GRANTED");
    assert.equal(grantedStatus.success, true);
    assert.equal(grantedStatus.bonusSwipesCount, 5);

    // H. Duplicate transaction_id is rejected (HTTP 409) and never grants a second reward
    const dupTxRes = await invokeAdMobSsvEndpoint(validSsvReq);
    assert.equal(dupTxRes.statusCode, 409);
    assert.match(dupTxRes.body.error, /Duplicate AdMob SSV transaction_id/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 5);

    // Replaying the same sessionId with a different transaction_id is also rejected (HTTP 409)
    const replaySessionReq = buildSignedAdMobSsvRequest({
      sessionId: session.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_replay_session_006",
    });
    const replaySessionRes = await invokeAdMobSsvEndpoint(replaySessionReq);
    assert.equal(replaySessionRes.statusCode, 409);
    assert.match(replaySessionRes.body.error, /already been processed/);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 5);

    // I. Expired session is rejected (HTTP 410) AND persists status="EXPIRED" in Firestore
    const expiredSessionId = "ssv_" + "e".repeat(48);
    await setDocData(`rewarded_ad_sessions/${expiredSessionId}`, {
      sessionId: expiredSessionId,
      userId: "alice",
      purpose: "MESSAGES",
      status: "PENDING",
      expectedRewardItem: "reward",
      expectedRewardAmount: 1,
      createdAt: Date.now() - 25 * 60 * 1000,
      expiresAt: Date.now() - 10 * 60 * 1000, // Past both expiresAt and grace period
    });
    const expiredReq = buildSignedAdMobSsvRequest({
      sessionId: expiredSessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      timestamp: String(Date.now()),
      transactionId: "tx_expired_007",
    });
    const expiredRes = await invokeAdMobSsvEndpoint(expiredReq);
    assert.equal(expiredRes.statusCode, 410);
    assert.match(expiredRes.body.error, /Rewarded ad session has expired/);
    assert.equal((await getDocData("users/alice")).bonusMessagesCount, 0);

    // Regression assertion: verify EXPIRED status was persisted in Firestore (not rolled back by transaction throw)
    const persistedExpiredDoc = await getDocData(`rewarded_ad_sessions/${expiredSessionId}`);
    assert.equal(persistedExpiredDoc.status, "EXPIRED");
    assert.ok(Number(persistedExpiredDoc.expiredAt) > 0);

    // J. Delayed callback within the callback delivery grace period (where signed reward event timestamp
    //    occurred inside [createdAt, expiresAt], and second allowlisted ad unit is used) is accepted (HTTP 200)
    const delayedSessionId = "ssv_" + "d".repeat(48);
    const delayedNow = Date.now();
    const delayedCreatedAt = delayedNow - 16 * 60 * 1000; // Created 16m ago
    const delayedExpiresAt = delayedNow - 60 * 1000; // Expired 1m ago (within 5m SSV_CALLBACK_DELIVERY_GRACE_MS)
    const validEventTsBeforeExpiry = delayedNow - 2 * 60 * 1000; // User earned reward 2m ago (before expiresAt!)
    await setDocData(`rewarded_ad_sessions/${delayedSessionId}`, {
      sessionId: delayedSessionId,
      userId: "alice",
      purpose: "MESSAGES",
      status: "PENDING",
      expectedRewardItem: "reward",
      expectedRewardAmount: 1,
      createdAt: delayedCreatedAt,
      expiresAt: delayedExpiresAt,
    });
    const delayedCallbackReq = buildSignedAdMobSsvRequest({
      sessionId: delayedSessionId,
      userId: "alice",
      adUnit: "ca-app-pub-5099694882796983/5534983962", // Second allowlisted ad unit ID
      rewardItem: "reward",
      rewardAmount: "1",
      timestamp: String(validEventTsBeforeExpiry),
      transactionId: "tx_delayed_grace_008",
    });
    const delayedCallbackRes = await invokeAdMobSsvEndpoint(delayedCallbackReq);
    assert.equal(delayedCallbackRes.statusCode, 200);
    assert.equal(delayedCallbackRes.body.success, true);
    assert.equal(delayedCallbackRes.body.status, "GRANTED");
    assert.equal(delayedCallbackRes.body.grantedMessages, 5);
    assert.equal((await getDocData("users/alice")).bonusMessagesCount, 5);

    // K. CLAIM_DAILY_BONUS remains separate from Rewarded Ad SSV and enforces once-per-day eligibility
    const dailyClaim = await cloudFunctions.recordUserUsageAction.run(
      { action: "CLAIM_DAILY_BONUS" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(dailyClaim.success, true);
    assert.equal(dailyClaim.bonusSwipesCount, 10); // 5 from SSV + 5 from daily bonus
    assert.equal(dailyClaim.bonusMessagesCount, 8); // 5 from delayed SSV + 3 from daily bonus
    await assert.rejects(
      () =>
        cloudFunctions.recordUserUsageAction.run(
          { action: "CLAIM_DAILY_BONUS" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Daily bonus already claimed today/
    );
  });

  test("5. Boost cannot be activated by non-premium client calls; Ad-based Boost activates exclusively via verified AdMob SSV callback", async () => {
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      premiumStatus: false,
      boostEndTime: 0,
    });

    // 1. Direct ACTIVATE_BOOST on recordUserUsageAction is rejected
    await assert.rejects(
      () =>
        cloudFunctions.recordUserUsageAction.run(
          { action: "ACTIVATE_BOOST" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Unrestricted ACTIVATE_BOOST is disabled/
    );

    // 2. Non-premium user calling activateUserBoost directly is rejected
    await assert.rejects(
      () =>
        cloudFunctions.activateUserBoost.run(
          {},
          { auth: { uid: "alice", token: {} } }
        ),
      /Boost activation requires an active Premium subscription/
    );
    assert.equal((await getDocData("users/alice")).boostEndTime, 0);

    // 3. Create a PENDING BOOST session via createRewardedAdSession and fulfill it via verified AdMob SSV callback
    const boostSession = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "BOOST" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(boostSession.status, "PENDING");
    assert.equal((await getDocData("users/alice")).boostEndTime, 0);

    const ssvBoostReq = buildSignedAdMobSsvRequest({
      sessionId: boostSession.sessionId,
      userId: "alice",
      rewardItem: "reward",
      rewardAmount: "1",
      transactionId: "tx_boost_ssv_9001",
    });
    const ssvBoostRes = await invokeAdMobSsvEndpoint(ssvBoostReq);
    assert.equal(ssvBoostRes.statusCode, 200);
    assert.equal(ssvBoostRes.body.status, "GRANTED");
    assert.ok(ssvBoostRes.body.boostEndTime > Date.now());
    assert.ok((await getDocData("users/alice")).boostEndTime > Date.now());

    // 4. Replaying the BOOST SSV callback or creating a new BOOST session while Boost is active is rejected
    const dupBoostRes = await invokeAdMobSsvEndpoint(ssvBoostReq);
    assert.equal(dupBoostRes.statusCode, 409);
    await assert.rejects(
      () =>
        cloudFunctions.createRewardedAdSession.run(
          { purpose: "BOOST" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Profile boost is already active/
    );
  });

  test("5B. Third Independent Security Review: Daily reward quota reservation (no multi-session bypass), expired/abandoned session slot release, raw signed query string parser hardening, and concurrent callback replay protection", async () => {
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      lastResetTimestamp: Date.now(),
    });

    const todayStr = new Date().toISOString().slice(0, 10);
    const quotaDocPath = `system_locks/reward_quota_alice_${todayStr}`;

    // =========================================================================
    // PART 1: Daily Reward Quota Reservation & Multi-Session Bypass Prevention
    // =========================================================================
    const createdSessions = [];
    for (let i = 0; i < 5; i++) {
      // Simulate 16s elapsed since previous session creation so cooldown is satisfied
      if (i > 0) {
        const currentQuota = await getDocData(quotaDocPath);
        await setDocData(quotaDocPath, {
          ...currentQuota,
          lastIssuedAt: Date.now() - 16 * 1000,
        });
      }
      const s = await cloudFunctions.createRewardedAdSession.run(
        { purpose: i % 2 === 0 ? "SWIPES" : "DISCOVER_PROFILES" },
        { auth: { uid: "alice", token: {} } }
      );
      assert.equal(s.status, "PENDING");
      createdSessions.push(s);
    }
    assert.equal(createdSessions.length, 5);

    const quotaAfter5Pending = await getDocData(quotaDocPath);
    assert.equal(quotaAfter5Pending.claimsCount, 0);
    assert.equal(quotaAfter5Pending.reservedCount, 5);

    // Even after cooldown elapses, creating a 6th session while 5 sessions are PENDING (or GRANTED)
    // MUST be rejected with resource-exhausted ("Daily rewarded ad limit reached.")!
    await setDocData(quotaDocPath, {
      ...quotaAfter5Pending,
      lastIssuedAt: Date.now() - 20 * 1000,
    });
    await assert.rejects(
      () =>
        cloudFunctions.createRewardedAdSession.run(
          { purpose: "SWIPES" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Daily rewarded ad limit reached/
    );

    // Concurrent createRewardedAdSession attempts at the limit are all rejected
    const concurrentAtLimit = await Promise.allSettled([
      cloudFunctions.createRewardedAdSession.run({ purpose: "SWIPES" }, { auth: { uid: "alice", token: {} } }),
      cloudFunctions.createRewardedAdSession.run({ purpose: "MESSAGES" }, { auth: { uid: "alice", token: {} } }),
    ]);
    assert.equal(concurrentAtLimit.filter((r) => r.status === "fulfilled").length, 0);

    // =========================================================================
    // PART 2: Abandoned & Expired Sessions Release Their Reserved Quota Slots
    // =========================================================================
    // A. Client cancels session #5 via cancelRewardedAdSession (e.g., onAdNotReady)
    const cancelRes = await cloudFunctions.cancelRewardedAdSession.run(
      { sessionId: createdSessions[4].sessionId },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(cancelRes.success, true);
    assert.equal(cancelRes.status, "ABANDONED");
    assert.equal((await getDocData(`rewarded_ad_sessions/${createdSessions[4].sessionId}`)).status, "ABANDONED");
    assert.equal((await getDocData(quotaDocPath)).reservedCount, 4);

    // An SSV callback arriving later for an ABANDONED session is rejected (HTTP 409) and grants 0 rewards
    const abandonedCallbackRes = await invokeAdMobSsvEndpoint(
      buildSignedAdMobSsvRequest({
        sessionId: createdSessions[4].sessionId,
        userId: "alice",
        transactionId: "tx_abandoned_session_01",
      })
    );
    assert.equal(abandonedCallbackRes.statusCode, 409);
    assert.match(abandonedCallbackRes.body.error, /already been processed \(status=ABANDONED\)/);

    // B. Session #4 expires without an SSV callback (expiresAt <= now);
    //    creating a new session automatically transitions #4 to EXPIRED and reclaims its slot!
    const s4Doc = await getDocData(`rewarded_ad_sessions/${createdSessions[3].sessionId}`);
    await setDocData(`rewarded_ad_sessions/${createdSessions[3].sessionId}`, {
      ...s4Doc,
      expiresAt: Date.now() - 1000,
    });
    const curQuotaBeforeExpireClean = await getDocData(quotaDocPath);
    await setDocData(quotaDocPath, {
      ...curQuotaBeforeExpireClean,
      lastIssuedAt: Date.now() - 20 * 1000,
    });

    const replacementSession4 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "MESSAGES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(replacementSession4.status, "PENDING");
    assert.equal((await getDocData(`rewarded_ad_sessions/${createdSessions[3].sessionId}`)).status, "EXPIRED");

    const curQuotaBeforeReplacement5 = await getDocData(quotaDocPath);
    await setDocData(quotaDocPath, {
      ...curQuotaBeforeReplacement5,
      lastIssuedAt: Date.now() - 20 * 1000,
    });
    const replacementSession5 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "SWIPES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(replacementSession5.status, "PENDING");
    assert.equal((await getDocData(quotaDocPath)).reservedCount, 5);

    // =========================================================================
    // PART 3: SSV Query Parsing Hardening (Raw Signed Bytes, Duplicates, Tail, Encoding, Reordered, req.query Override)
    // =========================================================================
    const targetSessionId = createdSessions[0].sessionId; // purpose = SWIPES (+5)

    // 3A. Duplicate mandatory parameter in signed query string is rejected (HTTP 400)
    const dupParamRaw = [
      "ad_network=5450213213286189855",
      "ad_unit=ca-app-pub-5099694882796983/3324514369",
      `custom_data=${targetSessionId}`,
      "reward_amount=1",
      "reward_item=reward",
      `timestamp=${Date.now()}`,
      "transaction_id=tx_dup_param_01",
      "user_id=alice",
      "user_id=bob",
    ].join("&");
    const dupParamReq = buildSignedAdMobSsvRequest({
      sessionId: targetSessionId,
      rawSignedContentOverride: dupParamRaw,
    });
    const dupParamRes = await invokeAdMobSsvEndpoint(dupParamReq);
    assert.equal(dupParamRes.statusCode, 400);
    assert.match(dupParamRes.body.error, /Duplicate query parameter 'user_id' is not allowed/);

    // 3B. Unsigned tail parameter after &signature=...&key_id=... is rejected (HTTP 400)
    const unsignedTailReq = buildSignedAdMobSsvRequest({
      sessionId: targetSessionId,
      userId: "alice",
      transactionId: "tx_unsigned_tail_02",
      rawTailSuffix: "&unsigned_extra=evil",
    });
    const unsignedTailRes = await invokeAdMobSsvEndpoint(unsignedTailReq);
    assert.equal(unsignedTailRes.statusCode, 400);
    assert.match(unsignedTailRes.body.error, /Unsigned tail parameter 'unsigned_extra'/);

    // 3C. Parameter duplicated in tail after &signature= (attempting parameter pollution) is rejected (HTTP 400)
    const pollutedTailReq = buildSignedAdMobSsvRequest({
      sessionId: targetSessionId,
      userId: "alice",
      transactionId: "tx_polluted_tail_03",
      rawTailSuffix: "&user_id=bob",
    });
    const pollutedTailRes = await invokeAdMobSsvEndpoint(pollutedTailReq);
    assert.equal(pollutedTailRes.statusCode, 400);
    assert.match(pollutedTailRes.body.error, /Duplicate query parameter 'user_id' is not allowed/);

    // 3D. Malformed query string (missing '?', invalid percent-encoding '%ZZ', or empty '&&' token) is rejected (HTTP 400)
    const badEncodingRes = await invokeAdMobSsvEndpoint(
      buildSignedAdMobSsvRequest({
        sessionId: targetSessionId,
        rawSignedContentOverride: `ad_unit=ca-app-pub-5099694882796983%ZZ3324514369&custom_data=${targetSessionId}&user_id=alice`,
      })
    );
    assert.equal(badEncodingRes.statusCode, 400);
    assert.match(badEncodingRes.body.error, /Invalid URL percent-encoding/);

    const noRawQueryRes = await invokeAdMobSsvEndpoint({
      method: "GET",
      url: "/admobRewardedSsvCallback",
      originalUrl: "/admobRewardedSsvCallback",
      query: {
        custom_data: targetSessionId,
        user_id: "alice",
        reward_item: "reward",
        reward_amount: "1",
        signature: "sig",
        key_id: TEST_ADMOB_KEY_ID,
      },
    });
    assert.equal(noRawQueryRes.statusCode, 400);
    assert.match(noRawQueryRes.body.error, /Missing raw query string/);

    // 3E. Reordered signed parameters + URL-encoded ad_unit (%2F) + tampered req.query override:
    //     Because parseAdMobSsvRequest parses strictly from raw signed bytes and ignores req.query,
    //     this valid signed callback succeeds and grants fixed +5 swipes!
    const reorderedEncodedSigned = [
      "user_id=alice",
      "transaction_id=tx_reordered_encoded_valid_101",
      `timestamp=${Date.now()}`,
      "reward_item=reward",
      "reward_amount=1",
      `custom_data=${targetSessionId}`,
      "ad_unit=ca-app-pub-5099694882796983%2F3324514369",
      "ad_network=5450213213286189855",
    ].join("&");
    const reorderedEncodedReq = buildSignedAdMobSsvRequest({
      sessionId: targetSessionId,
      rawSignedContentOverride: reorderedEncodedSigned,
      queryOverride: {
        // Attempt to override parsed parameters via req.query (must be completely ignored!)
        user_id: "attacker_override_uid",
        reward_amount: "999999",
        reward_item: "HACKED_ITEM",
        ad_unit: "ca-app-pub-0000000000000000/0000000000",
      },
    });
    const reorderedEncodedRes = await invokeAdMobSsvEndpoint(reorderedEncodedReq);
    assert.equal(reorderedEncodedRes.statusCode, 200);
    assert.equal(reorderedEncodedRes.body.status, "GRANTED");
    assert.equal(reorderedEncodedRes.body.grantedSwipes, 5);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 5);

    // =========================================================================
    // PART 4: Concurrent SSV Callback Replay Protection & Full 5-Reward Daily Cap
    // =========================================================================
    // Fire 2 concurrent SSV callbacks for createdSessions[1] (purpose = DISCOVER_PROFILES -> +10 swipes)
    // with different transaction IDs: exactly 1 must succeed (HTTP 200) and 1 must be rejected (HTTP 409)
    const s2ReqA = buildSignedAdMobSsvRequest({
      sessionId: createdSessions[1].sessionId,
      userId: "alice",
      transactionId: "tx_concurrent_s2_A",
    });
    const s2ReqB = buildSignedAdMobSsvRequest({
      sessionId: createdSessions[1].sessionId,
      userId: "alice",
      transactionId: "tx_concurrent_s2_B",
    });
    const [s2ResA, s2ResB] = await Promise.all([
      invokeAdMobSsvEndpoint(s2ReqA),
      invokeAdMobSsvEndpoint(s2ReqB),
    ]);
    const s2Codes = [s2ResA.statusCode, s2ResB.statusCode].sort();
    assert.deepEqual(s2Codes, [200, 409]);
    assert.equal((await getDocData("users/alice")).bonusSwipesCount, 15); // 5 + 10 = 15 (granted only once!)

    // Fulfill remaining 3 active sessions (#3, replacement #4, replacement #5) to reach 5 granted rewards today
    const remainingToGrant = [
      [createdSessions[2].sessionId, "tx_grant_3"],
      [replacementSession4.sessionId, "tx_grant_4"],
      [replacementSession5.sessionId, "tx_grant_5"],
    ];
    for (const [sid, tid] of remainingToGrant) {
      const res = await invokeAdMobSsvEndpoint(
        buildSignedAdMobSsvRequest({
          sessionId: sid,
          userId: "alice",
          transactionId: tid,
        })
      );
      assert.equal(res.statusCode, 200);
    }

    const quotaAfter5Granted = await getDocData(quotaDocPath);
    assert.equal(quotaAfter5Granted.claimsCount, 5);
    assert.equal(quotaAfter5Granted.reservedCount, 0);

    // Even if a rogue 6th PENDING session document existed in Firestore after 5 granted claims,
    // SSV callback rejects it with HTTP 429 and persists status="REJECTED", rejectedReason="DAILY_QUOTA_EXCEEDED"
    const extraSessionId = "ssv_" + "f".repeat(48);
    await setDocData(`rewarded_ad_sessions/${extraSessionId}`, {
      sessionId: extraSessionId,
      userId: "alice",
      purpose: "SWIPES",
      status: "PENDING",
      expectedRewardItem: "reward",
      expectedRewardAmount: 1,
      createdAt: Date.now() - 5000,
      expiresAt: Date.now() + 600000,
      date: todayStr,
    });
    const sixthCallbackRes = await invokeAdMobSsvEndpoint(
      buildSignedAdMobSsvRequest({
        sessionId: extraSessionId,
        userId: "alice",
        transactionId: "tx_sixth_over_quota_06",
      })
    );
    assert.equal(sixthCallbackRes.statusCode, 429);
    assert.match(sixthCallbackRes.body.error, /Daily rewarded ad claim limit reached/);
    const extraSessionAfterReject = await getDocData(`rewarded_ad_sessions/${extraSessionId}`);
    assert.equal(extraSessionAfterReject.status, "REJECTED");
    assert.equal(extraSessionAfterReject.rejectedReason, "DAILY_QUOTA_EXCEEDED");
  });

  // ===========================================================================
  // 3. ATOMIC USAGE ENFORCEMENT & CONCURRENCY (HIGH 3 & TEST 9)
  // ===========================================================================
  test("9. Concurrent swipe and message operations via performSwipeAction and sendChatMessageSecure cannot exceed server usage limits", async () => {
    const now = Date.now();
    // Seed Alice with 19/20 daily swipes used (only 1 swipe remaining) and 19/20 daily messages used (only 1 message remaining)
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      dailySwipesCount: 19,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 19,
      bonusMessagesCount: 0,
      lastResetTimestamp: now,
    });
    await setDocData("users/bob", {
      userId: "bob",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
    });
    await setDocData("users/charlie", {
      userId: "charlie",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
    });
    await setDocData("matches/alice_bob", {
      matchId: "alice_bob",
      participantIds: ["alice", "bob"],
    });

    // A: Fire two concurrent performSwipeAction requests when Alice has only 1 swipe remaining
    const swipeResults = await Promise.allSettled([
      cloudFunctions.performSwipeAction.run(
        { targetUserId: "bob", action: "LIKE", isSuperLike: false },
        { auth: { uid: "alice", token: {} } }
      ),
      cloudFunctions.performSwipeAction.run(
        { targetUserId: "charlie", action: "LIKE", isSuperLike: false },
        { auth: { uid: "alice", token: {} } }
      ),
    ]);

    const swipeFulfilled = swipeResults.filter((r) => r.status === "fulfilled");
    const swipeRejected = swipeResults.filter((r) => r.status === "rejected");
    assert.equal(swipeFulfilled.length, 1, "Exactly one swipe must succeed when 1 swipe remains");
    assert.equal(swipeRejected.length, 1, "The second concurrent swipe must fail with resource-exhausted");
    assert.match(swipeRejected[0].reason.message, /Daily swipe limit reached/);

    const aliceAfterSwipes = await getDocData("users/alice");
    assert.equal(aliceAfterSwipes.dailySwipesCount, 20);

    // B: Fire two concurrent sendChatMessageSecure requests when Alice has only 1 message remaining
    const msgResults = await Promise.allSettled([
      cloudFunctions.sendChatMessageSecure.run(
        { targetUserId: "bob", text: "First concurrent message", type: "TEXT" },
        { auth: { uid: "alice", token: {} } }
      ),
      cloudFunctions.sendChatMessageSecure.run(
        { targetUserId: "bob", text: "Second concurrent message", type: "TEXT" },
        { auth: { uid: "alice", token: {} } }
      ),
    ]);

    const msgFulfilled = msgResults.filter((r) => r.status === "fulfilled");
    const msgRejected = msgResults.filter((r) => r.status === "rejected");
    assert.equal(msgFulfilled.length, 1, "Exactly one message must succeed when 1 message remains");
    assert.equal(msgRejected.length, 1, "The second concurrent message must fail with resource-exhausted");
    assert.match(msgRejected[0].reason.message, /Daily message limit reached/);

    const aliceAfterMsgs = await getDocData("users/alice");
    assert.equal(aliceAfterMsgs.dailyMessagesSentCount, 20);
  });

  // ===========================================================================
  // 4. REGRESSION VERIFICATION OF PRIOR SECURITY CONTROLS
  // ===========================================================================
  test("Calendar DOB validation, reviewVerificationStatus fail-closed DOB checks, notification rate limiting, and report resolution concurrency remain enforced", async () => {
    const refDate = new Date("2026-11-08T00:00:00Z");
    assert.equal(isLeapYear(2000), true);
    assert.equal(calculateAgeFromDob("2000-02-31", refDate).valid, false);
    assert.equal(calculateAgeFromDob("2001-02-29", refDate).valid, false);
    assert.equal(calculateAgeFromDob("2000-02-29", refDate).isAdult, true);
    assert.equal(isUserApproved({ verificationStatus: "pending", isAdmin: true, role: "admin" }), false);
    assert.equal(isUserApprovedOrAdmin({ verificationStatus: "pending", isAdmin: true, role: "admin" }), false);

    // reviewVerificationStatus fails closed if private DOB is missing
    const adminContext = { auth: { uid: "admin_1", token: { admin: true, role: "admin" } } };
    await setDocData("users/user_no_dob", {
      userId: "user_no_dob",
      verificationStatus: "pending",
      isVerified: false,
    });
    await assert.rejects(
      () =>
        cloudFunctions.reviewVerificationStatus.run(
          { targetUserId: "user_no_dob", newStatus: "approved" },
          adminContext
        ),
      /canonical private DOB record.*is missing/
    );

    // Fail-closed notification rate limiting on transaction failure
    forceTransactionError = true;
    const onTxFailure = await checkNotificationRateLimit("alice", "bob", "LIKE", 200000);
    assert.equal(onTxFailure.allowed, false);
    assert.equal(onTxFailure.reason, "transaction_error");
    forceTransactionError = false;

    // Bidirectional hiddenUsers suppression
    await setDocData("users/alice", { userId: "alice", verificationStatus: "approved", isBanned: false, isSuspended: false });
    await setDocData("users/bob", { userId: "bob", verificationStatus: "approved", isBanned: false, isSuspended: false });
    await setDocData("users/bob/hiddenUsers/alice", { hiddenUid: "alice", createdAt: Date.now() });
    assert.equal(await isPairBlockedInFirestore("alice", "bob"), true);
    await deleteDocData("users/bob/hiddenUsers/alice");
    assert.equal(await isPairBlockedInFirestore("alice", "bob"), false);
  });

  // ===========================================================================
  // 5. SPARKMEET SECURITY AUDIT FIX — BACKEND PHASE 1 (4 TARGETED ISSUES)
  // ===========================================================================
  test("Backend Phase 1 — Issue 1: Reward cancellation cooldown rollback prevention with multiple & concurrent sessions", async () => {
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      lastResetTimestamp: Date.now(),
    });

    const todayStr = new Date().toISOString().slice(0, 10);
    const quotaDocPath = `system_locks/reward_quota_alice_${todayStr}`;

    // =========================================================================
    // A. Older-session cancellation while a newer pending session exists
    // =========================================================================
    // 1. Create Session 1 (s1)
    const s1 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "SWIPES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(s1.status, "PENDING");

    // Backdate s1's createdAt and quotaDoc.lastIssuedAt to 45 seconds ago so Session 2 can be created
    const t1 = Date.now() - 45 * 1000;
    const s1Doc = await getDocData(`rewarded_ad_sessions/${s1.sessionId}`);
    await setDocData(`rewarded_ad_sessions/${s1.sessionId}`, {
      ...s1Doc,
      createdAt: t1,
      previousLastIssuedAt: 0,
    });
    const qAfterS1 = await getDocData(quotaDocPath);
    await setDocData(quotaDocPath, {
      ...qAfterS1,
      lastIssuedAt: t1,
      previousLastIssuedAt: 0,
      reservedSessions: {
        [s1.sessionId]: {
          ...qAfterS1.reservedSessions[s1.sessionId],
          createdAt: t1,
          previousLastIssuedAt: 0,
        },
      },
    });

    // 2. Create Session 2 (s2) at current time (t2 > t1)
    const s2 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "MESSAGES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(s2.status, "PENDING");

    const qAfterS2 = await getDocData(quotaDocPath);
    const t2 = Number(qAfterS2.lastIssuedAt);
    assert.ok(t2 > t1, "Session 2 lastIssuedAt must be newer than Session 1 createdAt");
    assert.equal(qAfterS2.reservedCount, 2);

    // 3. Cancel OLDER Session 1 while newer Session 2 is still PENDING:
    //    lastIssuedAt MUST remain t2 (must NEVER roll back to t1 or 0!)
    const cancelOlderRes = await cloudFunctions.cancelRewardedAdSession.run(
      { sessionId: s1.sessionId },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(cancelOlderRes.success, true);
    assert.equal(cancelOlderRes.status, "ABANDONED");

    const qAfterCancelOlder = await getDocData(quotaDocPath);
    assert.equal(qAfterCancelOlder.reservedCount, 1);
    assert.equal(
      qAfterCancelOlder.lastIssuedAt,
      t2,
      "Cancelling older session s1 must preserve the newer cooldown timestamp t2"
    );
    assert.equal((await getDocData(`rewarded_ad_sessions/${s2.sessionId}`)).status, "PENDING");

    // Verify cooldown cannot be bypassed after cancelling older session s1
    await assert.rejects(
      () =>
        cloudFunctions.createRewardedAdSession.run(
          { purpose: "SWIPES" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Rewarded ad requested too frequently/
    );

    // =========================================================================
    // B. Cancelling two DIFFERENT older sessions concurrently while a newer PENDING session exists
    // =========================================================================
    // Backdate s2 to t2Old (40s ago), create s3 and backdate to t3Old (20s ago), then create s4 at t4 = now
    const t2Old = Date.now() - 40 * 1000;
    const s2Doc = await getDocData(`rewarded_ad_sessions/${s2.sessionId}`);
    await setDocData(`rewarded_ad_sessions/${s2.sessionId}`, {
      ...s2Doc,
      createdAt: t2Old,
      previousLastIssuedAt: 0,
    });
    await setDocData(quotaDocPath, {
      ...qAfterCancelOlder,
      lastIssuedAt: t2Old,
      previousLastIssuedAt: 0,
      reservedSessions: {
        [s2.sessionId]: {
          ...qAfterCancelOlder.reservedSessions[s2.sessionId],
          createdAt: t2Old,
          previousLastIssuedAt: 0,
        },
      },
    });

    const s3 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "DISCOVER_PROFILES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(s3.status, "PENDING");

    const t3Old = Date.now() - 20 * 1000;
    const s3Doc = await getDocData(`rewarded_ad_sessions/${s3.sessionId}`);
    await setDocData(`rewarded_ad_sessions/${s3.sessionId}`, {
      ...s3Doc,
      createdAt: t3Old,
      previousLastIssuedAt: t2Old,
    });
    const qAfterS3 = await getDocData(quotaDocPath);
    await setDocData(quotaDocPath, {
      ...qAfterS3,
      lastIssuedAt: t3Old,
      previousLastIssuedAt: t2Old,
      reservedSessions: {
        ...qAfterS3.reservedSessions,
        [s3.sessionId]: {
          ...qAfterS3.reservedSessions[s3.sessionId],
          createdAt: t3Old,
          previousLastIssuedAt: t2Old,
        },
      },
    });

    // Create newest session s4 at current time t4 (so s2, s3, s4 are all PENDING simultaneously)
    const s4 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "SWIPES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(s4.status, "PENDING");
    const qAfterS4 = await getDocData(quotaDocPath);
    const t4 = Number(qAfterS4.lastIssuedAt);
    assert.ok(t4 > t3Old && t3Old > t2Old);
    assert.equal(qAfterS4.reservedCount, 3);

    // Concurrently cancel TWO DIFFERENT sessions (s2 and s3) while newer session s4 remains PENDING
    const [concCancelS2, concCancelS3] = await Promise.all([
      cloudFunctions.cancelRewardedAdSession.run(
        { sessionId: s2.sessionId },
        { auth: { uid: "alice", token: {} } }
      ),
      cloudFunctions.cancelRewardedAdSession.run(
        { sessionId: s3.sessionId },
        { auth: { uid: "alice", token: {} } }
      ),
    ]);
    assert.equal(concCancelS2.success, true);
    assert.equal(concCancelS2.status, "ABANDONED");
    assert.equal(concCancelS3.success, true);
    assert.equal(concCancelS3.status, "ABANDONED");
    assert.equal((await getDocData(`rewarded_ad_sessions/${s2.sessionId}`)).status, "ABANDONED");
    assert.equal((await getDocData(`rewarded_ad_sessions/${s3.sessionId}`)).status, "ABANDONED");
    assert.equal((await getDocData(`rewarded_ad_sessions/${s4.sessionId}`)).status, "PENDING");

    const qAfterConcurrentDifferentOlder = await getDocData(quotaDocPath);
    assert.equal(qAfterConcurrentDifferentOlder.reservedCount, 1);
    assert.equal(
      qAfterConcurrentDifferentOlder.lastIssuedAt,
      t4,
      "Concurrent cancellation of two different older sessions (s2, s3) must preserve newer pending session s4's lastIssuedAt (t4)"
    );

    // Verify cooldown still cannot be bypassed immediately after concurrent cancellation of s2 and s3
    await assert.rejects(
      () =>
        cloudFunctions.createRewardedAdSession.run(
          { purpose: "MESSAGES" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Rewarded ad requested too frequently/
    );

    // =========================================================================
    // C. Cancelling two DIFFERENT sessions concurrently including the newest session (s4 and s5)
    // =========================================================================
    const t4Old = Date.now() - 20 * 1000;
    const s4Doc = await getDocData(`rewarded_ad_sessions/${s4.sessionId}`);
    await setDocData(`rewarded_ad_sessions/${s4.sessionId}`, {
      ...s4Doc,
      createdAt: t4Old,
    });
    await setDocData(quotaDocPath, {
      ...qAfterConcurrentDifferentOlder,
      lastIssuedAt: t4Old,
      reservedSessions: {
        [s4.sessionId]: {
          ...qAfterConcurrentDifferentOlder.reservedSessions[s4.sessionId],
          createdAt: t4Old,
        },
      },
    });

    const s5 = await cloudFunctions.createRewardedAdSession.run(
      { purpose: "MESSAGES" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(s5.status, "PENDING");
    const qAfterS5 = await getDocData(quotaDocPath);
    const t5 = Number(qAfterS5.lastIssuedAt);
    assert.ok(t5 > t4Old);
    assert.equal(qAfterS5.reservedCount, 2);

    // Concurrently cancel both different active sessions (older s4 AND newest s5)
    const [concCancelS4, concCancelS5] = await Promise.all([
      cloudFunctions.cancelRewardedAdSession.run(
        { sessionId: s4.sessionId },
        { auth: { uid: "alice", token: {} } }
      ),
      cloudFunctions.cancelRewardedAdSession.run(
        { sessionId: s5.sessionId },
        { auth: { uid: "alice", token: {} } }
      ),
    ]);
    assert.equal(concCancelS4.success, true);
    assert.equal(concCancelS4.status, "ABANDONED");
    assert.equal(concCancelS5.success, true);
    assert.equal(concCancelS5.status, "ABANDONED");

    const qAfterCancelAll = await getDocData(quotaDocPath);
    assert.equal(qAfterCancelAll.reservedCount, 0);
    assert.equal(
      qAfterCancelAll.lastIssuedAt,
      t5,
      "Concurrent cancellation of s4 and s5 must never roll back lastIssuedAt below t5"
    );

    // Even when all pending sessions are cancelled concurrently, cooldown (t5) cannot be bypassed!
    await assert.rejects(
      () =>
        cloudFunctions.createRewardedAdSession.run(
          { purpose: "SWIPES" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Rewarded ad requested too frequently/
    );
  });

  test("Backend Phase 1 — Issue 2: performSwipeAction verifies both sender and target are approved before writing any swipe, like, super-like, or match data", async () => {
    const now = Date.now();
    await setDocData("users/approved_alice", {
      userId: "approved_alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    await setDocData("users/pending_bob", {
      userId: "pending_bob",
      verificationStatus: "pending",
      isBanned: false,
      isSuspended: false,
      dailySwipesCount: 0,
      bonusSwipesCount: 0,
      lastResetTimestamp: now,
    });
    await setDocData("users/rejected_charlie", {
      userId: "rejected_charlie",
      verificationStatus: "rejected",
      isBanned: false,
      isSuspended: false,
    });
    await setDocData("users/suspended_dave", {
      userId: "suspended_dave",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: true,
    });

    // Pre-seed a reciprocal like from pending_bob -> approved_alice to verify that even if a reciprocal like exists,
    // swiping/liking an unapproved user is rejected BEFORE creating any swipe, like, super-like, or match!
    await setDocData("likes/pending_bob_approved_alice", {
      userId: "pending_bob",
      targetUserId: "approved_alice",
    });

    // A. Unapproved sender (pending_bob) cannot LIKE, SUPER_LIKE, or PASS approved_alice
    for (const action of ["LIKE", "SUPER_LIKE", "PASS"]) {
      await assert.rejects(
        () =>
          cloudFunctions.performSwipeAction.run(
            { targetUserId: "approved_alice", action, isSuperLike: action === "SUPER_LIKE" },
            { auth: { uid: "pending_bob", token: {} } }
          ),
        /Sender account must be approved to perform swipe or like actions/
      );
    }
    assert.equal(await getDocData("users/pending_bob/swipes/approved_alice"), undefined);
    assert.equal(await getDocData("likes/pending_bob_approved_alice_new"), undefined);
    assert.equal(await getDocData("users/pending_bob/likes/approved_alice"), undefined);
    assert.equal(await getDocData("users/approved_alice/likes_received/pending_bob"), undefined);
    assert.equal(await getDocData("matches/approved_alice_pending_bob"), undefined);
    assert.equal((await getDocData("users/pending_bob")).dailySwipesCount, 0);

    // B. Approved sender (approved_alice) cannot LIKE, SUPER_LIKE, or PASS unapproved target (pending_bob or rejected_charlie or suspended_dave)
    for (const action of ["LIKE", "SUPER_LIKE", "PASS"]) {
      await assert.rejects(
        () =>
          cloudFunctions.performSwipeAction.run(
            { targetUserId: "pending_bob", action, isSuperLike: action === "SUPER_LIKE" },
            { auth: { uid: "approved_alice", token: {} } }
          ),
        /Target user account must be approved/
      );
      await assert.rejects(
        () =>
          cloudFunctions.performSwipeAction.run(
            { targetUserId: "rejected_charlie", action, isSuperLike: action === "SUPER_LIKE" },
            { auth: { uid: "approved_alice", token: {} } }
          ),
        /Target user account must be approved/
      );
      await assert.rejects(
        () =>
          cloudFunctions.performSwipeAction.run(
            { targetUserId: "suspended_dave", action, isSuperLike: action === "SUPER_LIKE" },
            { auth: { uid: "approved_alice", token: {} } }
          ),
        /Target user is unavailable/
      );
    }

    // Verify zero swipe, like, super-like, match, or conversation documents were written and zero quota was consumed
    assert.equal(await getDocData("users/approved_alice/swipes/pending_bob"), undefined);
    assert.equal(await getDocData("likes/approved_alice_pending_bob"), undefined);
    assert.equal(await getDocData("users/approved_alice/likes/pending_bob"), undefined);
    assert.equal(await getDocData("users/pending_bob/likes_received/approved_alice"), undefined);
    assert.equal(await getDocData("matches/approved_alice_pending_bob"), undefined);
    assert.equal(await getDocData("conversations/approved_alice_pending_bob"), undefined);
    assert.equal((await getDocData("users/approved_alice")).dailySwipesCount, 0);
  });

  test("Backend Phase 1 — Issue 3: sendChatMessageSecure validates exact two participants in canonical match and conversation documents", async () => {
    const now = Date.now();
    await setDocData("users/alice", {
      userId: "alice",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      dailyMessagesSentCount: 0,
      bonusMessagesCount: 0,
      lastResetTimestamp: now,
    });
    await setDocData("users/bob", {
      userId: "bob",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
    });

    // Direct helper unit assertions on hasValidCanonicalParticipants
    assert.equal(hasValidCanonicalParticipants(null, "alice", "bob"), false);
    assert.equal(hasValidCanonicalParticipants({}, "alice", "bob"), false);
    assert.equal(hasValidCanonicalParticipants({ participantIds: ["alice"] }, "alice", "bob"), false);
    assert.equal(hasValidCanonicalParticipants({ participantIds: ["alice", "alice"] }, "alice", "bob"), false);
    assert.equal(hasValidCanonicalParticipants({ participantIds: ["alice", "bob", "mallory"] }, "alice", "bob"), false);
    assert.equal(hasValidCanonicalParticipants({ participantIds: ["alice", "charlie"] }, "alice", "bob"), false);
    assert.equal(
      hasValidCanonicalParticipants({ participantIds: ["alice", "bob"], userA: "alice", userB: "charlie" }, "alice", "bob"),
      false
    );
    assert.equal(hasValidCanonicalParticipants({ participantIds: ["alice", "bob"] }, "alice", "bob"), true);
    assert.equal(hasValidCanonicalParticipants({ participantIds: ["bob", "alice"] }, "alice", "bob"), true);

    // 1. Conversation document exists WITHOUT a canonical /matches/alice_bob document -> MUST be rejected!
    await setDocData("conversations/alice_bob", {
      conversationId: "alice_bob",
      participantIds: ["alice", "bob"],
    });
    await assert.rejects(
      () =>
        cloudFunctions.sendChatMessageSecure.run(
          { targetUserId: "bob", text: "Hello without match", type: "TEXT" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Cannot send message without an active match/
    );
    await deleteDocData("conversations/alice_bob");

    // 2. Malformed or unrelated /matches/alice_bob documents -> MUST all be rejected!
    const invalidMatchPayloads = [
      { matchId: "alice_bob" }, // missing participantIds
      { matchId: "alice_bob", participantIds: "alice_bob" }, // non-array
      { matchId: "alice_bob", participantIds: ["alice"] }, // length 1
      { matchId: "alice_bob", participantIds: ["alice", "alice"] }, // duplicate participant
      { matchId: "alice_bob", participantIds: ["alice", "bob", "mallory"] }, // length 3
      { matchId: "alice_bob", participantIds: ["alice", "charlie"] }, // unrelated participant
      { matchId: "alice_bob", participantIds: ["charlie", "dave"] }, // completely unrelated participants
      { matchId: "alice_bob", participantIds: ["alice", "bob"], userA: "alice", userB: "charlie" }, // mismatched userB
      { matchId: "alice_bob", participantIds: ["alice", "bob"], user1Id: "alice", user2Id: "mallory" }, // mismatched user2Id
      { matchId: "alice_bob", participantIds: ["alice", "bob"], participants: ["alice", "mallory"] }, // mismatched participants array
    ];

    for (const badMatch of invalidMatchPayloads) {
      await setDocData("matches/alice_bob", badMatch);
      await assert.rejects(
        () =>
          cloudFunctions.sendChatMessageSecure.run(
            { targetUserId: "bob", text: "Hello with bad match", type: "TEXT" },
            { auth: { uid: "alice", token: {} } }
          ),
        /Match participant validation failed/
      );
    }
    assert.equal((await getDocData("users/alice")).dailyMessagesSentCount, 0);

    // 3. Valid canonical /matches/alice_bob exists, but existing /conversations/alice_bob has tampered participants -> rejected!
    await setDocData("matches/alice_bob", {
      matchId: "alice_bob",
      userA: "alice",
      userB: "bob",
      participantIds: ["alice", "bob"],
    });
    await setDocData("conversations/alice_bob", {
      conversationId: "alice_bob",
      participantIds: ["alice", "mallory"],
    });
    await assert.rejects(
      () =>
        cloudFunctions.sendChatMessageSecure.run(
          { targetUserId: "bob", text: "Hello with corrupted conversation", type: "TEXT" },
          { auth: { uid: "alice", token: {} } }
        ),
      /Conversation participant validation failed/
    );
    await deleteDocData("conversations/alice_bob");

    // 4. Valid canonical /matches/alice_bob with exact participants ["alice", "bob"] succeeds
    const validMsgRes = await cloudFunctions.sendChatMessageSecure.run(
      { targetUserId: "bob", text: "Hello Bob!", type: "TEXT", messageId: "msg_valid_1" },
      { auth: { uid: "alice", token: {} } }
    );
    assert.equal(validMsgRes.success, true);
    assert.equal(validMsgRes.conversationId, "alice_bob");
    assert.equal((await getDocData("users/alice")).dailyMessagesSentCount, 1);
  });

  test("Backend Phase 1 — Issue 4: hasActivePremiumEntitlement fails closed on missing, zero, malformed, or expired expiry timestamps", async () => {
    const now = Date.now();

    // Direct unit checks on hasActivePremiumEntitlement
    assert.equal(hasActivePremiumEntitlement(null, null, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: false }, { premiumExpiryDate: now + 60000 }, now), false);
    // Missing expiry timestamp -> MUST return false (fail closed)
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, {}, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true, premiumStatus: true }, null, now), false);
    // Zero or negative expiry timestamp -> MUST return false
    assert.equal(hasActivePremiumEntitlement({ isPremium: true, premiumExpiryDate: 0 }, { premiumExpiryDate: 0 }, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: -5000 }, now), false);
    // Malformed / non-numeric / boolean / empty expiry timestamp -> MUST return false
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: "not-a-timestamp" }, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: "" }, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: NaN }, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: true }, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: {} }, now), false);
    // Expired timestamp (<= now) -> MUST return false
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: now }, now), false);
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: now - 1 }, now), false);
    // Canonical privData.premiumExpiryDate is expired/zero/malformed while userData has spoofed future timestamp -> MUST return false
    assert.equal(
      hasActivePremiumEntitlement({ isPremium: true, premiumExpiryDate: now + 86400000 }, { premiumExpiryDate: 0 }, now),
      false
    );
    assert.equal(
      hasActivePremiumEntitlement(
        { isPremium: true, premiumExpiryDate: now + 86400000 },
        { premiumExpiryDate: "malformed" },
        now
      ),
      false
    );
    assert.equal(
      hasActivePremiumEntitlement(
        { isPremium: true, premiumExpiryDate: now + 86400000 },
        { premiumExpiryDate: now - 1000 },
        now
      ),
      false
    );
    // Valid future timestamp (> now) -> returns true
    assert.equal(hasActivePremiumEntitlement({ isPremium: true }, { premiumExpiryDate: now + 60000 }, now), true);

    // End-to-end verification across activateUserBoost, performSwipeAction, and sendChatMessageSecure:
    await setDocData("users/bob", {
      userId: "bob",
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
    });
    await setDocData("matches/alice_bob", {
      matchId: "alice_bob",
      userA: "alice",
      userB: "bob",
      participantIds: ["alice", "bob"],
    });

    const invalidExpiryCases = [
      undefined,
      0,
      -100,
      "malformed_timestamp",
      "",
      now - 5000,
    ];

    for (const badExpiry of invalidExpiryCases) {
      const userPayload = {
        userId: "alice",
        verificationStatus: "approved",
        isBanned: false,
        isSuspended: false,
        isPremium: true,
        premiumStatus: true,
        dailySwipesCount: 20, // Free limit reached
        bonusSwipesCount: 0,
        dailyMessagesSentCount: 20, // Free limit reached
        bonusMessagesCount: 0,
        boostEndTime: 0,
        lastResetTimestamp: now,
      };
      const privPayload = { userId: "alice" };
      if (badExpiry !== undefined) {
        userPayload.premiumExpiryDate = badExpiry;
        privPayload.premiumExpiryDate = badExpiry;
      }
      await setDocData("users/alice", userPayload);
      await setDocData("users/alice/private/details", privPayload);

      // 1. activateUserBoost must fail closed
      await assert.rejects(
        () =>
          cloudFunctions.activateUserBoost.run(
            {},
            { auth: { uid: "alice", token: {} } }
          ),
        /Boost activation requires an active Premium subscription/
      );

      // 2. performSwipeAction must not grant unlimited swipes when expiry is missing/0/malformed/expired
      await assert.rejects(
        () =>
          cloudFunctions.performSwipeAction.run(
            { targetUserId: "bob", action: "LIKE", isSuperLike: false },
            { auth: { uid: "alice", token: {} } }
          ),
        /Daily swipe limit reached/
      );

      // 3. sendChatMessageSecure must not grant unlimited messages when expiry is missing/0/malformed/expired
      await assert.rejects(
        () =>
          cloudFunctions.sendChatMessageSecure.run(
            { targetUserId: "bob", text: "Should be blocked by quota", type: "TEXT" },
            { auth: { uid: "alice", token: {} } }
          ),
        /Daily message limit reached/
      );
    }
  });

  // ===========================================================================
  // 18. PHASE 2 REMEDIATION: SERVER-VERIFIED ADMOB SSV FEATURE UNLOCKS
  // ===========================================================================
  test("18. AdMob SSV feature unlocks (WHO_LIKED_ME, REWIND, PASSPORT, ADVANCED_FILTERS, CALL_DURATION) grant server-authoritative unlock timestamps only after verified SSV callback", async () => {
    const now = Date.now();
    await setDocData("users/alice", {
      userId: "alice",
      name: "Alice",
      verificationStatus: "approved",
      isVerified: true,
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      whoLikedMeEndTime: 0,
      rewindEndTime: 0,
      passportEndTime: 0,
      advancedFiltersEndTime: 0,
      callDurationEndTime: 0,
    });

    const unlockPurposes = [
      ["WHO_LIKED_ME", "whoLikedMeEndTime"],
      ["REWIND", "rewindEndTime"],
      ["PASSPORT", "passportEndTime"],
      ["ADVANCED_FILTERS", "advancedFiltersEndTime"],
      ["CALL_DURATION", "callDurationEndTime"],
    ];

    const todayStr = new Date().toISOString().slice(0, 10);
    const quotaDocPath = `system_locks/reward_quota_alice_${todayStr}`;

    for (let i = 0; i < unlockPurposes.length; i++) {
      const [purpose, fieldName] = unlockPurposes[i];
      if (i > 0) {
        const curQuota = await getDocData(quotaDocPath);
        await setDocData(quotaDocPath, {
          ...curQuota,
          lastIssuedAt: Date.now() - 20 * 1000,
        });
      }

      const sessionRes = await cloudFunctions.createRewardedAdSession.run(
        { purpose },
        { auth: { uid: "alice", token: {} } }
      );
      assert.equal(sessionRes.status, "PENDING");
      assert.equal(sessionRes.purpose, purpose);

      // Before SSV callback: unlock timestamp on user doc is still 0
      const userBefore = await getDocData("users/alice");
      assert.equal(Number(userBefore[fieldName] || 0), 0);

      // Signed AdMob SSV callback arrives
      const ssvReq = buildSignedAdMobSsvRequest({
        sessionId: sessionRes.sessionId,
        userId: "alice",
        transactionId: `tx_unlock_${purpose}_${i}`,
      });
      const ssvRes = await invokeAdMobSsvEndpoint(ssvReq);
      assert.equal(ssvRes.statusCode, 200);
      assert.equal(ssvRes.body.status, "GRANTED");

      // After SSV callback: unlock timestamp is > now on /users/alice, /users/alice/usage/daily, and getRewardedAdSessionStatus
      const userAfter = await getDocData("users/alice");
      assert.equal(Number(userAfter[fieldName]) > now, true, `Expected ${fieldName} > now for purpose ${purpose}`);

      const statusRes = await cloudFunctions.getRewardedAdSessionStatus.run(
        { sessionId: sessionRes.sessionId },
        { auth: { uid: "alice", token: {} } }
      );
      assert.equal(statusRes.status, "GRANTED");
      assert.equal(Number(statusRes[fieldName]) > now, true);
    }
  });

  // ===========================================================================
  // 19. PHASE 3 REMEDIATION: AUTHENTICATED ADMIN CLOUD FUNCTIONS & PERSISTENT AUDIT LOGS
  // ===========================================================================
  test("19. Admin Cloud Functions enforce custom claims, reject self-lockout, update VIP entitlements transactionally with private/details.premiumExpiryDate, and write persistent /admin_logs", async () => {
    await setDocData("users/admin_1", {
      userId: "admin_1",
      name: "Primary Admin",
      role: "admin",
      isAdmin: true,
      isVerified: true,
      verificationStatus: "approved",
    });
    await setDocData("users/spoof_admin", {
      userId: "spoof_admin",
      name: "Spoofed Firestore Role",
      role: "admin",
      isAdmin: true,
      isVerified: true,
      verificationStatus: "approved",
    });
    await setDocData("users/bob", {
      userId: "bob",
      name: "Bob Target",
      bio: "Original Bio",
      aboutMe: "Original About",
      photoUrl: "https://example.com/bob.jpg",
      profileImage: "https://example.com/bob.jpg",
      photoUrls: ["https://example.com/bob.jpg"],
      profileCompleted: true,
      isVerified: true,
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      premiumStatus: false,
      isPhotoBlurred: false,
    });
    await setDocData("users/bob/private/details", {
      userId: "bob",
      birthDate: "1998-05-15",
      premiumExpiryDate: 0,
    });
    await setDocData("users/to_delete", {
      userId: "to_delete",
      name: "Delete Target",
      verificationStatus: "approved",
    });

    const nonAdminContext = { auth: { uid: "spoof_admin", token: {} } };
    const adminContext = { auth: { uid: "admin_1", token: { admin: true, role: "admin" } } };

    // 1. Non-admin caller (even with Firestore role="admin") is rejected across all 10 admin callables
    const nonAdminCalls = [
      () => cloudFunctions.adminBanUser.run({ targetUserId: "bob", reason: "test" }, nonAdminContext),
      () => cloudFunctions.adminUnbanUser.run({ targetUserId: "bob" }, nonAdminContext),
      () => cloudFunctions.adminSuspendUser.run({ targetUserId: "bob", days: 7 }, nonAdminContext),
      () => cloudFunctions.adminDeleteUser.run({ targetUserId: "to_delete" }, nonAdminContext),
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "bob", isVerified: true }, nonAdminContext),
      () => cloudFunctions.adminGrantVip.run({ targetUserId: "bob", isVip: true }, nonAdminContext),
      () => cloudFunctions.adminResetUserPhoto.run({ targetUserId: "bob" }, nonAdminContext),
      () => cloudFunctions.adminResetUserBio.run({ targetUserId: "bob" }, nonAdminContext),
      () => cloudFunctions.adminTogglePhotoBlur.run({ targetUserId: "bob" }, nonAdminContext),
      () => cloudFunctions.adminSendBroadcast.run({ title: "Hi", message: "Msg" }, nonAdminContext),
    ];
    for (const callFn of nonAdminCalls) {
      await assert.rejects(callFn, /Admin custom claim required/);
    }

    // 2. Self-lockout protection: admin_1 cannot ban, suspend, delete, unverify, or revoke VIP on admin_1
    await assert.rejects(
      () => cloudFunctions.adminBanUser.run({ targetUserId: "admin_1", reason: "self" }, adminContext),
      /self-lockout protection/
    );
    await assert.rejects(
      () => cloudFunctions.adminSuspendUser.run({ targetUserId: "admin_1", days: 3 }, adminContext),
      /self-lockout protection/
    );
    await assert.rejects(
      () => cloudFunctions.adminDeleteUser.run({ targetUserId: "admin_1" }, adminContext),
      /self-lockout protection/
    );
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "admin_1", isVerified: false }, adminContext),
      /self-lockout protection/
    );
    await assert.rejects(
      () => cloudFunctions.adminGrantVip.run({ targetUserId: "admin_1", isVip: false }, adminContext),
      /self-lockout protection/
    );

    // 3. Execute all 10 admin mutations with valid admin custom claims
    await cloudFunctions.adminBanUser.run({ targetUserId: "bob", reason: "Spamming" }, adminContext);
    let bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.isBanned, true);
    assert.equal(bobDoc.verificationStatus, "banned");

    // Unbanning only removes the ban flag and preserves existing verificationStatus (does NOT auto-approve)
    await cloudFunctions.adminUnbanUser.run({ targetUserId: "bob" }, adminContext);
    bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.isBanned, false);
    assert.equal(bobDoc.verificationStatus, "banned");

    await cloudFunctions.adminSuspendUser.run({ targetUserId: "bob", days: 5 }, adminContext);
    bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.isSuspended, true);
    assert.equal(bobDoc.suspensionEndTimestamp > Date.now(), true);

    await cloudFunctions.adminVerifyUser.run({ targetUserId: "bob", isVerified: true }, adminContext);
    bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.isVerified, true);
    assert.equal(bobDoc.verificationStatus, "approved");

    // Grant VIP updates both /users/bob AND /users/bob/private/details.premiumExpiryDate transactionally
    const vipRes = await cloudFunctions.adminGrantVip.run({ targetUserId: "bob", isVip: true, durationDays: 30 }, adminContext);
    assert.equal(vipRes.success, true);
    bobDoc = await getDocData("users/bob");
    const bobPriv = await getDocData("users/bob/private/details");
    assert.equal(bobDoc.isPremium, true);
    assert.equal(bobDoc.premiumStatus, true);
    assert.equal(bobDoc.premiumType, "VIP_ADMIN");
    assert.equal(bobPriv.premiumExpiryDate > Date.now() + 29 * 86400000, true);
    assert.equal("subscriptionStatus" in bobPriv, false);
    assert.equal(hasActivePremiumEntitlement(bobDoc, bobPriv, Date.now()), true);

    await cloudFunctions.adminResetUserPhoto.run({ targetUserId: "bob" }, adminContext);
    bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.photoUrl, "");
    assert.deepEqual(bobDoc.photoUrls, []);

    await cloudFunctions.adminResetUserBio.run({ targetUserId: "bob" }, adminContext);
    bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.bio, "");
    assert.equal(bobDoc.aboutMe, "");

    await cloudFunctions.adminTogglePhotoBlur.run({ targetUserId: "bob" }, adminContext);
    bobDoc = await getDocData("users/bob");
    assert.equal(bobDoc.isPhotoBlurred, true);

    const bcastRes = await cloudFunctions.adminSendBroadcast.run(
      { title: "System Update", message: "Security patch applied" },
      adminContext
    );
    assert.equal(bcastRes.success, true);
    const bcastDoc = await getDocData(`broadcasts/${bcastRes.broadcastId}`);
    assert.equal(bcastDoc.title, "System Update");

    await cloudFunctions.adminDeleteUser.run({ targetUserId: "to_delete" }, adminContext);
    const deletedDoc = await getDocData("users/to_delete");
    assert.equal(deletedDoc, undefined);

    // 4. Verify persistent server-side audit logs in /admin_logs for all 10 actions
    const adminLogsSnap = await withDisabledRules((db) => db.collection("admin_logs").get());
    const loggedActions = adminLogsSnap.docs.map((d) => d.data().action);
    for (const expectedAction of [
      "BAN_USER",
      "UNBAN_USER",
      "SUSPEND_USER",
      "VERIFY_USER",
      "GRANT_VIP",
      "RESET_PHOTO",
      "RESET_BIO",
      "TOGGLE_PHOTO_BLUR",
      "SEND_BROADCAST",
      "DELETE_USER",
    ]) {
      assert.equal(
        loggedActions.includes(expectedAction),
        true,
        `Expected /admin_logs to contain persistent audit entry for ${expectedAction}`
      );
    }
  });

  test("20. Remediation M-1: adminGrantVip keeps private/details schema compliant so target user can update FCM token and location under Firestore Security Rules (both grant and revoke)", async () => {
    const adminContext = { auth: { uid: "admin_vip", token: { admin: true, role: "admin" } } };

    await setDocData("users/vip_target", {
      userId: "vip_target",
      name: "VIP Target User",
      profileCompleted: true,
      isVerified: true,
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      premiumStatus: false,
    });
    await setDocData("users/vip_target/private/details", {
      userId: "vip_target",
      email: "vip_target@sparkmeet.app",
      birthDate: "1996-08-20",
      coins: 100,
      premiumExpiryDate: 0,
      updatedAt: Date.now() - 10000,
    });

    // 1. Grant VIP using adminGrantVip Cloud Function
    const grantRes = await cloudFunctions.adminGrantVip.run(
      { targetUserId: "vip_target", isVip: true, durationDays: 30 },
      adminContext
    );
    assert.equal(grantRes.success, true);
    assert.equal(grantRes.isPremium, true);

    const privAfterGrant = await getDocData("users/vip_target/private/details");
    assert.equal("subscriptionStatus" in privAfterGrant, false, "subscriptionStatus must NOT be written to private/details");
    assert.equal(privAfterGrant.userId, "vip_target");
    assert.equal(privAfterGrant.premiumExpiryDate > Date.now() + 29 * 86400000, true);

    // 2. Authenticate as target user and perform legitimate client updates to private/details under firestore.rules
    const targetUserDb = testEnv.authenticatedContext("vip_target").firestore();
    const privDocRef = targetUserDb.collection("users").doc("vip_target").collection("private").doc("details");

    // 3a. Client updates FCM token on private/details (as in SparkRepository.syncFcmToken)
    await assertSucceeds(
      privDocRef.set(
        {
          userId: "vip_target",
          fcmToken: "fcm_valid_token_abc1234567890",
          fcmTokens: ["fcm_valid_token_abc1234567890"],
          fcmTokenUpdatedAt: Date.now(),
          updatedAt: Date.now(),
        },
        { merge: true }
      )
    );

    // 3b. Client updates GPS location on private/details (as in SparkRepository.updateUserLocation)
    await assertSucceeds(
      privDocRef.set(
        {
          userId: "vip_target",
          latitude: 37.7749,
          longitude: -122.4194,
          updatedAt: Date.now(),
        },
        { merge: true }
      )
    );

    // Confirm client still cannot tamper with premiumExpiryDate or coins even after VIP grant
    await assertFails(
      privDocRef.set(
        {
          userId: "vip_target",
          premiumExpiryDate: Date.now() + 365 * 86400000,
          updatedAt: Date.now(),
        },
        { merge: true }
      )
    );

    // 5. Test VIP revocation via adminGrantVip(isVip: false)
    const revokeRes = await cloudFunctions.adminGrantVip.run(
      { targetUserId: "vip_target", isVip: false },
      adminContext
    );
    assert.equal(revokeRes.success, true);
    assert.equal(revokeRes.isPremium, false);
    assert.equal(revokeRes.premiumExpiryDate, 0);

    const pubAfterRevoke = await getDocData("users/vip_target");
    const privAfterRevoke = await getDocData("users/vip_target/private/details");
    assert.equal(pubAfterRevoke.isPremium, false);
    assert.equal(pubAfterRevoke.premiumStatus, false);
    assert.equal(pubAfterRevoke.premiumType, "");
    assert.equal(privAfterRevoke.premiumExpiryDate, 0);
    assert.equal("subscriptionStatus" in privAfterRevoke, false);
    assert.equal(hasActivePremiumEntitlement(pubAfterRevoke, privAfterRevoke, Date.now()), false);

    // Confirm target user can still update FCM token and location on private/details after VIP revocation
    await assertSucceeds(
      privDocRef.set(
        {
          userId: "vip_target",
          fcmToken: "fcm_rotated_token_xyz9876543210",
          fcmTokenUpdatedAt: Date.now(),
          latitude: 34.0522,
          longitude: -118.2437,
          updatedAt: Date.now(),
        },
        { merge: true }
      )
    );
  });

  test("21. Remediation M-2: adminVerifyUser enforces 18+ calendar DOB & profileCompleted==true, keeps unverify working, and adminUnbanUser does not auto-approve", async () => {
    const adminContext = { auth: { uid: "admin_mod", token: { admin: true, role: "admin" } } };

    // Case 1: Valid adult (18+) with completed profile -> succeeds and updates age from private DOB
    await setDocData("users/adult_complete", {
      userId: "adult_complete",
      name: "Adult Complete",
      profileCompleted: true,
      isVerified: false,
      verificationStatus: "pending",
      age: 99, // spoofed public age that should be overwritten by verified backend age
    });
    await setDocData("users/adult_complete/private/details", {
      userId: "adult_complete",
      birthDate: "1999-04-10",
    });

    const verifyOk = await cloudFunctions.adminVerifyUser.run(
      { targetUserId: "adult_complete", isVerified: true },
      adminContext
    );
    assert.equal(verifyOk.success, true);
    assert.equal(verifyOk.status, "approved");
    const adultDoc = await getDocData("users/adult_complete");
    assert.equal(adultDoc.isVerified, true);
    assert.equal(adultDoc.verificationStatus, "approved");
    assert.equal(adultDoc.age < 99 && adultDoc.age >= 18, true);

    // Unverify functionality remains available without requiring DOB re-validation
    const unverifyOk = await cloudFunctions.adminVerifyUser.run(
      { targetUserId: "adult_complete", isVerified: false },
      adminContext
    );
    assert.equal(unverifyOk.success, true);
    assert.equal(unverifyOk.status, "pending");
    const unverifiedDoc = await getDocData("users/adult_complete");
    assert.equal(unverifiedDoc.isVerified, false);
    assert.equal(unverifiedDoc.verificationStatus, "pending");

    // Case 2: Underage user (age < 18) -> rejected (fail closed)
    await setDocData("users/underage_user", {
      userId: "underage_user",
      name: "Underage User",
      profileCompleted: true,
      isVerified: false,
      verificationStatus: "pending",
    });
    await setDocData("users/underage_user/private/details", {
      userId: "underage_user",
      birthDate: "2012-09-15",
    });
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "underage_user", isVerified: true }, adminContext),
      /under 18|invalid calendar date/
    );
    assert.equal((await getDocData("users/underage_user")).verificationStatus, "pending");

    // Case 3: Missing DOB in private/details (or missing private/details doc) -> rejected (fail closed)
    await setDocData("users/missing_dob_user", {
      userId: "missing_dob_user",
      name: "Missing DOB User",
      profileCompleted: true,
      isVerified: false,
      verificationStatus: "pending",
    });
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "missing_dob_user", isVerified: true }, adminContext),
      /private DOB record .* is missing/
    );
    await setDocData("users/missing_dob_user/private/details", {
      userId: "missing_dob_user",
      email: "missing_dob@sparkmeet.app",
    });
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "missing_dob_user", isVerified: true }, adminContext),
      /birthDate is missing/
    );
    assert.equal((await getDocData("users/missing_dob_user")).verificationStatus, "pending");

    // Case 4: Invalid calendar DOB (e.g. non-leap Feb 29) and future DOB -> rejected (fail closed)
    await setDocData("users/invalid_dob_user", {
      userId: "invalid_dob_user",
      name: "Invalid DOB User",
      profileCompleted: true,
      isVerified: false,
      verificationStatus: "pending",
    });
    await setDocData("users/invalid_dob_user/private/details", {
      userId: "invalid_dob_user",
      birthDate: "1999-02-29",
    });
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "invalid_dob_user", isVerified: true }, adminContext),
      /under 18, in the future, or invalid calendar date/
    );

    await setDocData("users/invalid_dob_user/private/details", {
      userId: "invalid_dob_user",
      birthDate: "2099-01-01",
    });
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "invalid_dob_user", isVerified: true }, adminContext),
      /under 18, in the future, or invalid calendar date/
    );
    assert.equal((await getDocData("users/invalid_dob_user")).verificationStatus, "pending");

    // Case 5: Incomplete profile (profileCompleted == false or missing) -> rejected even with valid adult DOB
    await setDocData("users/incomplete_user", {
      userId: "incomplete_user",
      name: "Incomplete Profile User",
      profileCompleted: false,
      isVerified: false,
      verificationStatus: "not_submitted",
    });
    await setDocData("users/incomplete_user/private/details", {
      userId: "incomplete_user",
      birthDate: "1995-03-10",
    });
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "incomplete_user", isVerified: true }, adminContext),
      /profileCompleted must be true/
    );
    assert.equal((await getDocData("users/incomplete_user")).verificationStatus, "not_submitted");

    // Case 6: adminUnbanUser only removes ban and preserves existing verificationStatus (never auto-approves)
    await setDocData("users/banned_pending_user", {
      userId: "banned_pending_user",
      name: "Banned Pending User",
      profileCompleted: false,
      isBanned: true,
      bannedReason: "Suspicious activity",
      isVerified: false,
      verificationStatus: "pending",
    });
    const unbanRes = await cloudFunctions.adminUnbanUser.run(
      { targetUserId: "banned_pending_user" },
      adminContext
    );
    assert.equal(unbanRes.success, true);
    assert.equal(unbanRes.verificationStatus, "pending");
    const unbannedDoc = await getDocData("users/banned_pending_user");
    assert.equal(unbannedDoc.isBanned, false);
    assert.equal(unbannedDoc.bannedReason, "");
    assert.equal(unbannedDoc.verificationStatus, "pending", "Unban must preserve existing verificationStatus and never auto-approve");
    assert.equal(unbannedDoc.isVerified, false);
  });

  test("22. Additional Admin Cloud Functions regression coverage: adminVerifyUser, adminResetUserPhoto, adminResetUserBio, adminTogglePhotoBlur, and failed-action audit rollback", async () => {
    const adminContext = { auth: { uid: "admin_ops", token: { admin: true, role: "admin" } } };

    await setDocData("users/mod_target", {
      userId: "mod_target",
      name: "Moderation Target",
      profileCompleted: true,
      bio: "My old bio text",
      aboutMe: "My old aboutMe text",
      photoUrl: "https://example.com/photo1.jpg",
      profileImage: "https://example.com/photo1.jpg",
      photoURL: "https://example.com/photo1.jpg",
      photoUrls: ["https://example.com/photo1.jpg", "https://example.com/photo2.jpg"],
      profilePhotos: ["https://example.com/photo1.jpg"],
      images: ["https://example.com/photo1.jpg"],
      isPhotoBlurred: false,
      isVerified: false,
      verificationStatus: "pending",
    });
    await setDocData("users/mod_target/private/details", {
      userId: "mod_target",
      birthDate: "1994-11-22",
    });

    // 1. adminResetUserPhoto clears all photo fields and logs RESET_PHOTO
    const resetPhotoRes = await cloudFunctions.adminResetUserPhoto.run(
      { targetUserId: "mod_target" },
      adminContext
    );
    assert.equal(resetPhotoRes.success, true);
    assert.equal(resetPhotoRes.action, "RESET_PHOTO");
    let targetDoc = await getDocData("users/mod_target");
    assert.equal(targetDoc.photoUrl, "");
    assert.equal(targetDoc.profileImage, "");
    assert.equal(targetDoc.photoURL, "");
    assert.deepEqual(targetDoc.photoUrls, []);
    assert.deepEqual(targetDoc.profilePhotos, []);
    assert.deepEqual(targetDoc.images, []);

    // 2. adminResetUserBio clears bio and aboutMe and logs RESET_BIO
    const resetBioRes = await cloudFunctions.adminResetUserBio.run(
      { targetUserId: "mod_target" },
      adminContext
    );
    assert.equal(resetBioRes.success, true);
    assert.equal(resetBioRes.action, "RESET_BIO");
    targetDoc = await getDocData("users/mod_target");
    assert.equal(targetDoc.bio, "");
    assert.equal(targetDoc.aboutMe, "");

    // 3. adminTogglePhotoBlur toggles blur state on and off and logs TOGGLE_PHOTO_BLUR
    const blurOnRes = await cloudFunctions.adminTogglePhotoBlur.run(
      { targetUserId: "mod_target" },
      adminContext
    );
    assert.equal(blurOnRes.success, true);
    assert.equal(blurOnRes.isPhotoBlurred, true);
    targetDoc = await getDocData("users/mod_target");
    assert.equal(targetDoc.isPhotoBlurred, true);
    assert.equal(targetDoc.photoModerationStatus, "blurred");

    const blurOffRes = await cloudFunctions.adminTogglePhotoBlur.run(
      { targetUserId: "mod_target" },
      adminContext
    );
    assert.equal(blurOffRes.success, true);
    assert.equal(blurOffRes.isPhotoBlurred, false);
    targetDoc = await getDocData("users/mod_target");
    assert.equal(targetDoc.isPhotoBlurred, false);
    assert.equal(targetDoc.photoModerationStatus, "approved");

    // 4. Failed admin actions on non-existent users roll back without creating misleading /admin_logs entries
    const logsBeforeFail = await withDisabledRules((db) => db.collection("admin_logs").get());
    const countBeforeFail = logsBeforeFail.size;

    await assert.rejects(
      () => cloudFunctions.adminResetUserPhoto.run({ targetUserId: "non_existent_uid" }, adminContext),
      /Target user not found/
    );
    await assert.rejects(
      () => cloudFunctions.adminResetUserBio.run({ targetUserId: "non_existent_uid" }, adminContext),
      /Target user not found/
    );
    await assert.rejects(
      () => cloudFunctions.adminTogglePhotoBlur.run({ targetUserId: "non_existent_uid" }, adminContext),
      /Target user not found/
    );
    await assert.rejects(
      () => cloudFunctions.adminVerifyUser.run({ targetUserId: "non_existent_uid", isVerified: true }, adminContext),
      /Target user not found/
    );

    const logsAfterFail = await withDisabledRules((db) => db.collection("admin_logs").get());
    assert.equal(
      logsAfterFail.size,
      countBeforeFail,
      "Failed admin actions must not create misleading audit log records in /admin_logs"
    );
  });

  // ---------------------------------------------------------------------------
  // 23. Google Cloud Application Default Credentials (ADC) & Runtime Service Account
  // ---------------------------------------------------------------------------
  test("23. verifyAndActivateSubscription configures runtime serviceAccount sparkmeet-play-billing@zivox-430e7.iam.gserviceaccount.com and uses ADC", async () => {
    const fn = cloudFunctions.verifyAndActivateSubscription;

    // 1. Verify runtime endpoint metadata & _runtimeOptions on verifyAndActivateSubscription
    assert.ok(fn._runtimeOptions, "verifyAndActivateSubscription must declare runtimeOptions via functions.runWith(...)");
    assert.equal(
      fn._runtimeOptions.serviceAccount,
      PLAY_BILLING_RUNTIME_SERVICE_ACCOUNT,
      "verifyAndActivateSubscription must configure runtime serviceAccount sparkmeet-play-billing@zivox-430e7.iam.gserviceaccount.com"
    );
    assert.equal(
      fn.__endpoint?.serviceAccountEmail,
      "sparkmeet-play-billing@zivox-430e7.iam.gserviceaccount.com"
    );

    // 2. Static source verification of functions/index.js
    const indexJsSource = fs.readFileSync(path.resolve(__dirname, "../index.js"), "utf8");
    assert.match(
      indexJsSource,
      /exports\.verifyAndActivateSubscription\s*=\s*functions\s*\.runWith\(\{\s*serviceAccount:\s*PLAY_BILLING_RUNTIME_SERVICE_ACCOUNT\s*\}\)\s*\.https\.onCall/,
      "functions/index.js must explicitly configure serviceAccount on verifyAndActivateSubscription via functions.runWith"
    );
    assert.doesNotMatch(
      indexJsSource,
      /GOOGLE_PLAY_SERVICE_ACCOUNT_JSON/,
      "functions/index.js must have no dependency on GOOGLE_PLAY_SERVICE_ACCOUNT_JSON"
    );

    // 3. Verify getGooglePlayAuthClient provides ADC client with androidpublisher scope
    const authClient = getGooglePlayAuthClient();
    assert.ok(authClient, "getGooglePlayAuthClient() must return an auth client instance");
    assert.deepEqual(
      authClient.scopes,
      ["https://www.googleapis.com/auth/androidpublisher"],
      "getGooglePlayAuthClient() must request the https://www.googleapis.com/auth/androidpublisher scope"
    );

    // 4. Verify successful subscription verification using ADC verifier
    await setDocData("users/adc_test_user", {
      userId: "adc_test_user",
      uid: "adc_test_user",
      isPremium: false,
      premiumStatus: false,
    });
    const futureExpiryMs = Date.now() + 30 * 24 * 60 * 60 * 1000;

    let verifierCalledWith = null;
    _setGooglePlayVerifierForTesting(async (params) => {
      verifierCalledWith = params;
      return {
        subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
        acknowledgementState: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED",
        externalAccountIdentifiers: { obfuscatedExternalAccountId: "adc_test_user" },
        lineItems: [
          {
            productId: "monthly",
            expiryTime: new Date(futureExpiryMs).toISOString(),
          },
        ],
      };
    });

    try {
      const res = await cloudFunctions.verifyAndActivateSubscription.run(
        {
          purchaseToken: "valid_adc_purchase_token_1234567890",
          packageName: "com.aistudio.sparkmeet.app",
        },
        { auth: { uid: "adc_test_user" } }
      );

      assert.equal(res.success, true);
      assert.equal(res.status, "active");
      assert.equal(verifierCalledWith?.packageName, "com.aistudio.sparkmeet.app");
      assert.equal(verifierCalledWith?.purchaseToken, "valid_adc_purchase_token_1234567890");

      const userAfter = await getDocData("users/adc_test_user");
      assert.equal(userAfter.isPremium, true);
      assert.equal(userAfter.premiumStatus, true);
      assert.equal(userAfter.premiumType, "monthly");
    } finally {
      _setGooglePlayVerifierForTesting(null);
    }
  });
});



