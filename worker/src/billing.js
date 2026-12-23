/**
 * Google Play Billing Subscription Verification for Cloudflare Workers
 * Mirrors functions/index.js `verifyAndActivateSubscription` and Firestore security rules
 * using Google Play Android Publisher API + Firestore REST API v1 transactions.
 */

import { getGoogleAccessToken } from "./googleAuth.js";
import { base64UrlToJson, base64UrlToUint8Array } from "./auth.js";
import {
  getDocument,
  beginTransaction,
  commitWrites,
  buildSetWrite,
} from "./firestore.js";

const DEFAULT_PACKAGE_NAME = "com.aistudio.sparkmeet.app";
const ANDROID_PUBLISHER_SCOPE = "https://www.googleapis.com/auth/androidpublisher";
const GOOGLE_OAUTH_CERTS_URL = "https://www.googleapis.com/oauth2/v3/certs";

// Google Play retains subscriber access for ACTIVE, IN_GRACE_PERIOD, and CANCELED until expiryTime.
// ON_HOLD, PAUSED, PENDING, REVOKED, and EXPIRED never grant Premium.
const ENTITLED_PLAY_STATES = new Set([
  "SUBSCRIPTION_STATE_ACTIVE",
  "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
  "SUBSCRIPTION_STATE_CANCELED",
]);

const RTDN_NOTIFICATION_LABELS = {
  1: "SUBSCRIPTION_RECOVERED",
  2: "SUBSCRIPTION_RENEWED",
  3: "SUBSCRIPTION_CANCELED",
  4: "SUBSCRIPTION_PURCHASED",
  5: "SUBSCRIPTION_ON_HOLD",
  6: "SUBSCRIPTION_IN_GRACE_PERIOD",
  7: "SUBSCRIPTION_RESTARTED",
  8: "SUBSCRIPTION_PRICE_CHANGE_CONFIRMED",
  9: "SUBSCRIPTION_DEFERRED",
  10: "SUBSCRIPTION_PAUSED",
  11: "SUBSCRIPTION_PAUSE_SCHEDULE_CHANGED",
  12: "SUBSCRIPTION_REVOKED",
  13: "SUBSCRIPTION_EXPIRED",
  20: "SUBSCRIPTION_PENDING_PURCHASE_CANCELED",
};

const PRODUCT_ID_TO_TYPE = {
  sparkmeet_premium: "MATANG_PREMIUM",
  sparkmeet_premium_monthly: "PREMIUM_MONTHLY",
  sparkmeet_premium_annual: "PREMIUM_ANNUAL",
  sparkmeet_vip_monthly: "VIP_MONTHLY",
  sparkmeet_vip_annual: "VIP_ANNUAL",
  monthly: "monthly",
  annual: "annual",
  premiumyearly: "premiumyearly",
  spark_premium_monthly: "PREMIUM_MONTHLY",
  spark_premium_yearly: "PREMIUM_YEARLY",
  spark_plus_monthly: "PLUS",
  spark_gold_monthly: "GOLD",
  spark_platinum_monthly: "PLATINUM",
  spark_boost_pack: "BOOST",
  plus: "PLUS",
  gold: "GOLD",
  platinum: "PLATINUM",
  premium_monthly: "PREMIUM_MONTHLY",
  premium_yearly: "PREMIUM_YEARLY",
};

export class BillingHttpError extends Error {
  constructor(statusCode, message, code = "") {
    super(message);
    this.name = "BillingHttpError";
    this.statusCode = statusCode;
    if (code) this.code = code;
  }
}

let customPlayVerifierForTesting = null;
let customPlayAcknowledgerForTesting = null;
let customGoogleOidcJwksFetcherForTesting = null;
let googleOidcJwksCache = { keys: [], expiresAt: 0 };

const BILLING_RATE_WINDOW_MS = 60 * 1000;
const BILLING_RATE_MAX_REQUESTS = 20;
const billingRateBuckets = new Map();

export function _setCustomPlayVerifierForTesting(verifier) {
  customPlayVerifierForTesting = verifier;
}

export function _setCustomPlayAcknowledgerForTesting(acknowledger) {
  customPlayAcknowledgerForTesting = acknowledger;
}

export function _setCustomGoogleOidcJwksFetcherForTesting(fetcher) {
  customGoogleOidcJwksFetcherForTesting = fetcher;
  googleOidcJwksCache = { keys: [], expiresAt: 0 };
}

export function _clearBillingRateLimitForTesting() {
  billingRateBuckets.clear();
}

function enforceBillingRateLimit(callerUid, nowMs = Date.now()) {
  if (billingRateBuckets.size > 2000) {
    for (const [k, entry] of billingRateBuckets.entries()) {
      if (!entry || entry.resetAt <= nowMs) {
        billingRateBuckets.delete(k);
      }
    }
  }

  const current = billingRateBuckets.get(callerUid);
  if (!current || current.resetAt <= nowMs) {
    billingRateBuckets.set(callerUid, {
      count: 1,
      resetAt: nowMs + BILLING_RATE_WINDOW_MS,
    });
    return;
  }

  if (current.count >= BILLING_RATE_MAX_REQUESTS) {
    throw new BillingHttpError(
      429,
      "Too many subscription verification requests. Please wait a minute and try again."
    );
  }
  current.count += 1;
}

function isValidPurchaseToken(token) {
  if (typeof token !== "string") return false;
  const trimmed = token.trim();
  if (trimmed.length < 16 || trimmed.length > 512) return false;
  if (/[\s/?#\\]/.test(trimmed) || trimmed.includes("..")) return false;
  return true;
}

function isSafeDocIdPart(val) {
  return typeof val === "string" && /^[a-zA-Z0-9._:-]{1,128}$/.test(val);
}

function decodeBase64Json(base64Str) {
  if (typeof base64Str !== "string" || !base64Str.trim()) {
    throw new BillingHttpError(400, "Missing Pub/Sub message.data payload.");
  }
  try {
    let normalized = base64Str.trim().replace(/-/g, "+").replace(/_/g, "/");
    while (normalized.length % 4 !== 0) {
      normalized += "=";
    }
    const binary = atob(normalized);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i);
    }
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch (err) {
    throw new BillingHttpError(400, `Invalid Pub/Sub base64 JSON payload: ${err.message}`);
  }
}

async function getGoogleOidcJwks(forceRefresh = false) {
  const now = Date.now();
  if (!forceRefresh && googleOidcJwksCache.keys.length > 0 && googleOidcJwksCache.expiresAt > now) {
    return googleOidcJwksCache.keys;
  }

  if (customGoogleOidcJwksFetcherForTesting) {
    const keys = await customGoogleOidcJwksFetcherForTesting(forceRefresh);
    const list = Array.isArray(keys) ? keys : [];
    googleOidcJwksCache = { keys: list, expiresAt: now + 3600000 };
    return list;
  }

  try {
    const res = await fetch(GOOGLE_OAUTH_CERTS_URL, {
      cf: forceRefresh
        ? { cacheTtl: 0, cacheEverything: false }
        : { cacheTtl: 3600, cacheEverything: true },
    });
    if (!res.ok) {
      throw new BillingHttpError(503, `Failed to fetch Google OIDC certs: HTTP ${res.status}`);
    }
    const data = await res.json();
    const keys = Array.isArray(data?.keys) ? data.keys : [];
    googleOidcJwksCache = { keys, expiresAt: now + 3600000 };
    return keys;
  } catch (err) {
    if (err instanceof BillingHttpError) throw err;
    throw new BillingHttpError(503, `Google OIDC cert fetch failed: ${err?.message || "network error"}`);
  }
}

/**
 * Verifies Google Cloud Pub/Sub push OIDC Bearer JWT (RS256) against configured audience
 * and push service account email. Fails closed whenever configuration or token claims are invalid.
 */
async function verifyPubSubOidcToken(request, env) {
  const expectedAudience =
    typeof env?.PUBSUB_AUDIENCE === "string" ? env.PUBSUB_AUDIENCE.trim() : "";
  const expectedServiceAccountEmail =
    typeof env?.PUBSUB_PUSH_SERVICE_ACCOUNT_EMAIL === "string"
      ? env.PUBSUB_PUSH_SERVICE_ACCOUNT_EMAIL.trim().toLowerCase()
      : "";

  if (!expectedAudience || !expectedServiceAccountEmail) {
    throw new BillingHttpError(
      503,
      "Pub/Sub RTDN webhook authentication is not configured (PUBSUB_AUDIENCE and PUBSUB_PUSH_SERVICE_ACCOUNT_EMAIL required)."
    );
  }

  const authHeader = request.headers.get("Authorization") || "";
  if (!authHeader.startsWith("Bearer ")) {
    throw new BillingHttpError(401, "Missing or invalid Pub/Sub Authorization Bearer token.");
  }

  const token = authHeader.slice(7).trim();
  const parts = token.split(".");
  if (parts.length !== 3) {
    throw new BillingHttpError(401, "Malformed Pub/Sub OIDC JWT structure.");
  }

  const [headerB64, payloadB64, signatureB64] = parts;
  let header;
  let payload;
  try {
    header = base64UrlToJson(headerB64);
    payload = base64UrlToJson(payloadB64);
  } catch (err) {
    throw new BillingHttpError(401, `Failed to parse Pub/Sub OIDC JWT: ${err.message}`);
  }

  if (header?.alg !== "RS256" || typeof header?.kid !== "string" || !header.kid.trim()) {
    throw new BillingHttpError(401, "Invalid Pub/Sub OIDC JWT algorithm or missing kid.");
  }

  let jwks;
  try {
    jwks = await getGoogleOidcJwks(false);
  } catch (err) {
    if (err instanceof BillingHttpError) throw err;
    throw new BillingHttpError(503, `Google OIDC cert lookup failed: ${err?.message || "upstream error"}`);
  }

  let matchingKey = jwks.find((k) => k && k.kid === header.kid);
  if (!matchingKey) {
    try {
      jwks = await getGoogleOidcJwks(true);
    } catch (err) {
      if (err instanceof BillingHttpError) throw err;
      throw new BillingHttpError(503, `Google OIDC cert refresh failed: ${err?.message || "upstream error"}`);
    }
    matchingKey = jwks.find((k) => k && k.kid === header.kid);
  }
  if (!matchingKey) {
    throw new BillingHttpError(401, `Google OIDC public key '${header.kid}' not found.`);
  }

  if (typeof signatureB64 !== "string" || !signatureB64.trim()) {
    throw new BillingHttpError(401, "Missing Pub/Sub OIDC JWT signature.");
  }

  let signatureBytes;
  try {
    signatureBytes = base64UrlToUint8Array(signatureB64);
  } catch (_sigDecodeErr) {
    throw new BillingHttpError(401, "Malformed Pub/Sub OIDC JWT signature encoding.");
  }

  let isValidSig = false;
  try {
    const cryptoKey = await crypto.subtle.importKey(
      "jwk",
      matchingKey,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"]
    );
    isValidSig = await crypto.subtle.verify(
      "RSASSA-PKCS1-v1_5",
      cryptoKey,
      signatureBytes,
      new TextEncoder().encode(`${headerB64}.${payloadB64}`)
    );
  } catch (_verifyErr) {
    throw new BillingHttpError(401, "Invalid Pub/Sub OIDC JWT signature.");
  }
  if (!isValidSig) {
    throw new BillingHttpError(401, "Invalid Pub/Sub OIDC JWT signature.");
  }

  const nowSec = Math.floor(Date.now() / 1000);
  if (payload?.iss !== "https://accounts.google.com" && payload?.iss !== "accounts.google.com") {
    throw new BillingHttpError(401, `Invalid OIDC issuer '${payload?.iss}'.`);
  }
  if (payload?.aud !== expectedAudience) {
    throw new BillingHttpError(403, "Invalid OIDC audience for Pub/Sub webhook.");
  }
  if (typeof payload?.exp !== "number" || !Number.isFinite(payload.exp) || payload.exp <= nowSec) {
    throw new BillingHttpError(401, "Pub/Sub OIDC JWT has expired.");
  }
  if (payload?.nbf !== undefined) {
    if (typeof payload.nbf !== "number" || !Number.isFinite(payload.nbf) || payload.nbf > nowSec + 300) {
      throw new BillingHttpError(401, "Pub/Sub OIDC JWT is not yet valid (nbf).");
    }
  }
  if (payload?.iat !== undefined) {
    if (typeof payload.iat !== "number" || !Number.isFinite(payload.iat) || payload.iat > nowSec + 300) {
      throw new BillingHttpError(401, "Pub/Sub OIDC JWT iat is invalid.");
    }
  }

  const tokenEmail =
    typeof payload?.email === "string" ? payload.email.trim().toLowerCase() : "";
  if (payload?.email_verified !== true || !tokenEmail || tokenEmail !== expectedServiceAccountEmail) {
    throw new BillingHttpError(403, "Pub/Sub OIDC service account email unauthorized.");
  }

  return payload;
}

async function fetchGooglePlaySubscriptionV2(env, packageName, purchaseToken) {
  if (customPlayVerifierForTesting) {
    return await customPlayVerifierForTesting({ packageName, purchaseToken });
  }

  const accessToken = await getGoogleAccessToken(env, [ANDROID_PUBLISHER_SCOPE]);
  const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
    packageName
  )}/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchaseToken)}`;

  let res;
  try {
    res = await fetch(url, {
      method: "GET",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        Accept: "application/json",
      },
    });
  } catch (networkErr) {
    throw new BillingHttpError(
      502,
      `Google Play subscription verification network error: ${networkErr?.message || "network error"}.`,
      "PLAY_API_NETWORK_ERROR"
    );
  }

  if (!res.ok) {
    const isGone = res.status === 404 || res.status === 410;
    const err = new BillingHttpError(
      isGone ? 412 : 502,
      `Google Play subscription verification failed (HTTP ${res.status}).`,
      isGone ? "PLAY_TOKEN_GONE" : "PLAY_API_UPSTREAM_ERROR"
    );
    err.playStatus = res.status;
    throw err;
  }

  return await res.json();
}

async function acknowledgeGooglePlaySubscription(env, packageName, productId, purchaseToken) {
  if (customPlayAcknowledgerForTesting) {
    const res = await customPlayAcknowledgerForTesting({ packageName, productId, purchaseToken });
    if (res === false || (res && res.ok === false)) {
      const status = res?.status || 502;
      throw new BillingHttpError(
        502,
        `Failed to acknowledge Google Play subscription (HTTP ${status}).`
      );
    }
    return;
  }

  const accessToken = await getGoogleAccessToken(env, [ANDROID_PUBLISHER_SCOPE]);
  const ackUrl = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
    packageName
  )}/purchases/subscriptions/${encodeURIComponent(productId)}/tokens/${encodeURIComponent(
    purchaseToken
  )}:acknowledge`;

  let ackRes;
  try {
    ackRes = await fetch(ackUrl, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });
  } catch (_networkErr) {
    throw new BillingHttpError(
      503,
      "Network error while acknowledging Google Play subscription."
    );
  }

  if (ackRes.status !== 200 && ackRes.status !== 204) {
    throw new BillingHttpError(
      502,
      `Failed to acknowledge Google Play subscription (HTTP ${ackRes.status}).`
    );
  }
}

async function revokeSubscriptionIfOwned(
  env,
  {
    callerUid,
    cleanToken,
    productId,
    subscriptionType,
    verifiedExpiryTime,
    subscriptionState,
    acknowledgementState,
    now,
    extraTokenLockFields = null,
    rtdnLockWrite = null,
  }
) {
  const tokenLockPath = `system_locks/purchase_${cleanToken}`;
  const userPath = `users/${callerUid}`;
  const privateDetailsPath = `users/${callerUid}/private/details`;
  const subPath = `users/${callerUid}/subscriptions/${subscriptionType}`;

  const tx = await beginTransaction(env);
  const [tokenSnap, userSnap, privateSnap] = await Promise.all([
    getDocument(env, tokenLockPath, tx),
    getDocument(env, userPath, tx),
    getDocument(env, privateDetailsPath, tx),
  ]);

  const lockOwner = tokenSnap?.data?.userId;
  const isLockOwnedByCaller = lockOwner === callerUid;
  const isLockSuperseded = tokenSnap?.data?.status === "SUPERSEDED";
  const currentStoredToken =
    typeof privateSnap?.data?.purchaseToken === "string"
      ? privateSnap.data.purchaseToken.trim()
      : "";
  const isDifferentActiveTokenStored =
    currentStoredToken.length > 0 && currentStoredToken !== cleanToken;
  const isCurrentTokenMatch = currentStoredToken === cleanToken;

  if (
    !userSnap?.data ||
    !isLockOwnedByCaller ||
    isLockSuperseded ||
    !isCurrentTokenMatch
  ) {
    return {
      revoked: false,
      superseded: isLockSuperseded || isDifferentActiveTokenStored,
    };
  }

  const writes = [
    buildSetWrite(
      env,
      tokenLockPath,
      {
        status: subscriptionState || "INACTIVE",
        expiryTime: verifiedExpiryTime,
        subscriptionState: subscriptionState || "INACTIVE",
        acknowledgementState,
        updatedAt: now,
        ...(extraTokenLockFields || {}),
      },
      true
    ),
    buildSetWrite(
      env,
      userPath,
      {
        isPremium: false,
        premiumStatus: false,
        premiumType: "",
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      privateDetailsPath,
      {
        userId: callerUid,
        premiumExpiryDate: verifiedExpiryTime,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      subPath,
      {
        userId: callerUid,
        productId,
        subscriptionType,
        purchaseToken: cleanToken,
        expiryTime: verifiedExpiryTime,
        isAutoRenewing: false,
        status: subscriptionState || "INACTIVE",
        subscriptionState: subscriptionState || "INACTIVE",
        acknowledgementState,
        verifiedByServer: true,
        updatedAt: now,
      },
      true
    ),
  ];
  if (rtdnLockWrite) {
    writes.push(rtdnLockWrite);
  }
  await commitWrites(env, writes, tx);
  return { revoked: true, superseded: false };
}

export async function handleVerifyAndActivateSubscription(env, authUser, body) {
  const callerUid = typeof authUser?.uid === "string" ? authUser.uid.trim() : "";
  if (!callerUid) {
    throw new BillingHttpError(401, "Authenticated Firebase UID is required.");
  }

  if (!body || typeof body !== "object" || Array.isArray(body)) {
    throw new BillingHttpError(400, "Valid JSON object body is required.");
  }

  enforceBillingRateLimit(callerUid);

  const expectedPackageName =
    (typeof env?.PACKAGE_NAME === "string" && env.PACKAGE_NAME.trim()) || DEFAULT_PACKAGE_NAME;
  if (body.packageName !== undefined && typeof body.packageName !== "string") {
    throw new BillingHttpError(400, "packageName must be a string.");
  }
  const packageName =
    typeof body.packageName === "string" && body.packageName.trim()
      ? body.packageName.trim()
      : expectedPackageName;

  if (packageName.length > 128 || packageName !== expectedPackageName) {
    throw new BillingHttpError(
      403,
      `Invalid package name '${packageName.slice(0, 64)}'. Expected '${expectedPackageName}'.`
    );
  }

  const cleanToken = typeof body.purchaseToken === "string" ? body.purchaseToken.trim() : "";
  if (!isValidPurchaseToken(cleanToken)) {
    throw new BillingHttpError(400, "Valid purchaseToken is required.");
  }

  // 1. Verify purchase directly with Google Play Android Publisher API (subscriptionsv2.get)
  let subV2;
  try {
    subV2 = await fetchGooglePlaySubscriptionV2(env, expectedPackageName, cleanToken);
  } catch (err) {
    if (err instanceof BillingHttpError) throw err;
    throw new BillingHttpError(
      502,
      `Google Play purchase verification failed: ${err?.message || "API error"}.`
    );
  }

  if (!subV2 || typeof subV2 !== "object") {
    throw new BillingHttpError(502, "Invalid response from Google Play Developer API.");
  }

  if (subV2.packageName && subV2.packageName !== expectedPackageName) {
    throw new BillingHttpError(403, "Google Play purchase record package name mismatch.");
  }

  // 2. Enforce strict ownership binding: obfuscatedExternalAccountId === authenticated Firebase UID
  const extIds = subV2.externalAccountIdentifiers || {};
  const ownerAccountId = String(
    extIds.obfuscatedExternalAccountId ||
      extIds.obfuscatedExternalProfileId ||
      subV2.obfuscatedExternalAccountId ||
      ""
  ).trim();

  if (!ownerAccountId || ownerAccountId !== callerUid) {
    throw new BillingHttpError(
      403,
      "Purchase ownership verification failed: obfuscatedExternalAccountId does not match authenticated user."
    );
  }

  // 3. Validate lineItems & allowlisted product ID mapping (fail closed for unknown products)
  const lineItem = Array.isArray(subV2.lineItems) ? subV2.lineItems[0] : null;
  const productId = typeof lineItem?.productId === "string" ? lineItem.productId.trim() : "";
  const subscriptionType = PRODUCT_ID_TO_TYPE[productId.toLowerCase()];

  if (!productId || !subscriptionType) {
    throw new BillingHttpError(
      403,
      `Unrecognized or unauthorized Google Play productId '${productId}'.`
    );
  }

  const now = Date.now();
  const parsedPurchaseTime = subV2.startTime ? Date.parse(subV2.startTime) : now;
  const verifiedPurchaseTime =
    Number.isFinite(parsedPurchaseTime) && parsedPurchaseTime > 0 ? parsedPurchaseTime : now;
  const parsedExpiryTime = lineItem?.expiryTime ? Date.parse(lineItem.expiryTime) : NaN;
  const verifiedExpiryTime = Number.isFinite(parsedExpiryTime) ? parsedExpiryTime : 0;

  const subscriptionState = String(subV2.subscriptionState || "");
  let acknowledgementState = String(subV2.acknowledgementState || "");
  const isAutoRenewing =
    subscriptionState === "SUBSCRIPTION_STATE_CANCELED"
      ? false
      : Boolean(lineItem?.autoRenewingPlan?.autoRenewEnabled);
  const linkedPurchaseToken =
    typeof subV2.linkedPurchaseToken === "string" ? subV2.linkedPurchaseToken.trim() : "";

  const isStateEntitled = ENTITLED_PLAY_STATES.has(subscriptionState);
  const isNotExpired = verifiedExpiryTime > now;

  // 4. Never acknowledge invalid, pending, expired, paused, on-hold, or past/equal-expiry canceled purchases.
  // Safely revoke any prior entitlement ONLY when this token is still the active (non-superseded) token.
  if (!isStateEntitled || !isNotExpired) {
    const revokeResult = await revokeSubscriptionIfOwned(env, {
      callerUid,
      cleanToken,
      productId,
      subscriptionType,
      verifiedExpiryTime,
      subscriptionState,
      acknowledgementState,
      now,
    });

    if (revokeResult.superseded) {
      throw new BillingHttpError(
        409,
        "This purchase has been superseded by a newer subscription and cannot be restored."
      );
    }

    throw new BillingHttpError(
      412,
      `Subscription cannot be activated (state=${subscriptionState || "UNKNOWN"}, expired=${!isNotExpired}).`
    );
  }

  const tokenLockPath = `system_locks/purchase_${cleanToken}`;
  const hasLinkedToken =
    isValidPurchaseToken(linkedPurchaseToken) && linkedPurchaseToken !== cleanToken;
  const linkedLockPath = hasLinkedToken ? `system_locks/purchase_${linkedPurchaseToken}` : null;
  const userPath = `users/${callerUid}`;
  const privateDetailsPath = `users/${callerUid}/private/details`;
  const subPath = `users/${callerUid}/subscriptions/${subscriptionType}`;

  // 5. Pre-validate user profile, ban status, replay lock, and superseded status BEFORE acknowledging.
  const [preUserSnap, preTokenSnap, preLinkedSnap] = await Promise.all([
    getDocument(env, userPath),
    getDocument(env, tokenLockPath),
    linkedLockPath ? getDocument(env, linkedLockPath) : Promise.resolve(null),
  ]);

  if (!preUserSnap?.data) {
    throw new BillingHttpError(404, "User profile not found.");
  }
  if (preUserSnap.data.isBanned === true || preUserSnap.data.isSuspended === true) {
    throw new BillingHttpError(
      403,
      "User account is banned or suspended and cannot activate a subscription."
    );
  }
  if (preTokenSnap?.data?.userId && preTokenSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Purchase token is already bound to another account.");
  }
  if (preTokenSnap?.data?.status === "SUPERSEDED") {
    throw new BillingHttpError(
      409,
      "This purchase has been superseded by a newer subscription and cannot be restored."
    );
  }
  if (preLinkedSnap?.data?.userId && preLinkedSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Linked renewal purchase token belongs to another account.");
  }

  // 6. Acknowledge only when PENDING and only after all Play + ownership + user checks pass.
  // Already-acknowledged purchases skip this step idempotently so retries finish Firestore activation.
  if (acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
    await acknowledgeGooglePlaySubscription(env, expectedPackageName, productId, cleanToken);
    acknowledgementState = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED";
  } else if (acknowledgementState !== "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED") {
    throw new BillingHttpError(
      412,
      `Subscription acknowledgement state '${acknowledgementState || "UNKNOWN"}' is not confirmed.`
    );
  }

  // 7. Atomically lock token, supersede linked renewal token, and activate entitlement in Firestore.
  const tx = await beginTransaction(env);
  const reads = [getDocument(env, tokenLockPath, tx), getDocument(env, userPath, tx)];
  if (linkedLockPath) {
    reads.push(getDocument(env, linkedLockPath, tx));
  }
  const [tokenSnap, userSnap, linkedSnap] = await Promise.all(reads);

  if (!userSnap?.data) {
    throw new BillingHttpError(404, "User profile not found.");
  }
  if (userSnap.data.isBanned === true || userSnap.data.isSuspended === true) {
    throw new BillingHttpError(
      403,
      "User account is banned or suspended and cannot activate a subscription."
    );
  }
  if (tokenSnap?.data?.userId && tokenSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Purchase token is already bound to another account.");
  }
  if (tokenSnap?.data?.status === "SUPERSEDED") {
    throw new BillingHttpError(
      409,
      "This purchase has been superseded by a newer subscription and cannot be restored."
    );
  }
  if (linkedSnap?.data?.userId && linkedSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Linked renewal purchase token belongs to another account.");
  }

  const writes = [];
  if (linkedLockPath) {
    writes.push(
      buildSetWrite(
        env,
        linkedLockPath,
        {
          userId: callerUid,
          status: "SUPERSEDED",
          supersededAt: now,
          updatedAt: now,
        },
        true
      )
    );
  }

  writes.push(
    buildSetWrite(
      env,
      tokenLockPath,
      {
        userId: callerUid,
        packageName: expectedPackageName,
        productId,
        subscriptionType,
        purchaseTime: verifiedPurchaseTime,
        expiryTime: verifiedExpiryTime,
        subscriptionState,
        acknowledgementState,
        status: "ACTIVE",
        verifiedAt: now,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      userPath,
      {
        isPremium: true,
        premiumStatus: true,
        premiumType: subscriptionType,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      privateDetailsPath,
      {
        userId: callerUid,
        premiumExpiryDate: verifiedExpiryTime,
        purchaseToken: cleanToken,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      subPath,
      {
        userId: callerUid,
        packageName: expectedPackageName,
        productId,
        subscriptionType,
        purchaseToken: cleanToken,
        purchaseTime: verifiedPurchaseTime,
        expiryTime: verifiedExpiryTime,
        isAutoRenewing,
        subscriptionState,
        acknowledgementState,
        status: "ACTIVE",
        verifiedByServer: true,
        updatedAt: now,
      },
      true
    )
  );

  await commitWrites(env, writes, tx);

  return {
    success: true,
    status: "active",
    userId: callerUid,
    productId,
    subscriptionType,
    purchaseTime: verifiedPurchaseTime,
    expiryTime: verifiedExpiryTime,
    isAutoRenewing,
    subscriptionState,
    acknowledgementState,
  };
}

/**
 * Google Play Real-Time Developer Notifications (RTDN) Pub/Sub Push Webhook Handler.
 *
 * Security & correctness guarantees:
 * 1. Authenticates Google Pub/Sub OIDC Bearer JWT (RS256, issuer, audience, service account email).
 * 2. Never grants or revokes entitlement from raw Pub/Sub JSON alone — queries Google Play
 *    Android Publisher API `subscriptionsv2.get` as sole authoritative source of truth.
 * 3. Resolves Firebase UID ownership strictly from existing purchase lock / linked token lock
 *    and/or verified Play `obfuscatedExternalAccountId` (rejecting mismatched accounts).
 * 4. Guarantees idempotency per Pub/Sub `messageId` and guards against out-of-order stale events
 *    or superseded renewal tokens revoking a newer active subscription.
 */
function getPlayGoneStatus(err) {
  const candidates = [err?.playStatus, err?.status, err?.statusCode];
  for (const code of candidates) {
    if (code === 404 || code === 410) return code;
  }
  if (
    err instanceof BillingHttpError &&
    err.statusCode === 412 &&
    typeof err.message === "string" &&
    /\bHTTP (404|410)\b/.test(err.message)
  ) {
    return err.message.includes("410") ? 410 : 404;
  }
  return null;
}

async function handleVoidedPurchaseFallback(
  env,
  { messageId, rtdnLockPath, cleanToken, expectedPackageName, sanitizedEventTime, playGoneStatus, now }
) {
  const tokenLockPath = `system_locks/purchase_${cleanToken}`;
  const tx = await beginTransaction(env);
  const [msgLockSnap, tokenSnap] = await Promise.all([
    getDocument(env, rtdnLockPath, tx),
    getDocument(env, tokenLockPath, tx),
  ]);

  if (msgLockSnap?.data) {
    return {
      success: true,
      idempotent: true,
      processed: false,
      messageId,
      status: msgLockSnap.data.status || "ALREADY_PROCESSED",
    };
  }

  const targetUid =
    typeof tokenSnap?.data?.userId === "string" ? tokenSnap.data.userId.trim() : "";
  if (!targetUid) {
    await commitWrites(
      env,
      [
        buildSetWrite(
          env,
          rtdnLockPath,
          {
            messageId,
            category: "VOIDED_PURCHASE",
            playStatus: playGoneStatus,
            status: "UNKNOWN_OWNER",
            processedAt: now,
          },
          true
        ),
      ],
      tx
    );
    return {
      success: true,
      processed: false,
      messageId,
      reason: "UNKNOWN_PURCHASE_OWNER",
    };
  }

  if (
    tokenSnap?.data?.packageName &&
    tokenSnap.data.packageName !== expectedPackageName
  ) {
    throw new BillingHttpError(
      403,
      "Stored purchase token lock packageName mismatch during voided fallback.",
      "PACKAGE_MISMATCH"
    );
  }

  const [userSnap, privateSnap] = await Promise.all([
    getDocument(env, `users/${targetUid}`, tx),
    getDocument(env, `users/${targetUid}/private/details`, tx),
  ]);

  if (!userSnap?.data) {
    throw new BillingHttpError(
      404,
      "Target user profile not found for voided RTDN fallback.",
      "USER_NOT_FOUND"
    );
  }

  const lastRtdnEventTs = Number(tokenSnap?.data?.lastRtdnEventTimeMillis || 0);
  if (lastRtdnEventTs > 0 && sanitizedEventTime < lastRtdnEventTs) {
    await commitWrites(
      env,
      [
        buildSetWrite(
          env,
          rtdnLockPath,
          {
            messageId,
            userId: targetUid,
            category: "VOIDED_PURCHASE",
            eventTimeMillis: sanitizedEventTime,
            status: "STALE_IGNORED",
            processedAt: now,
          },
          true
        ),
      ],
      tx
    );
    return {
      success: true,
      processed: false,
      messageId,
      reason: "STALE_EVENT",
    };
  }

  const currentStoredToken =
    typeof privateSnap?.data?.purchaseToken === "string"
      ? privateSnap.data.purchaseToken.trim()
      : "";
  const isSupersededOrReplaced =
    tokenSnap?.data?.status === "SUPERSEDED" ||
    (currentStoredToken.length > 0 && currentStoredToken !== cleanToken);

  if (isSupersededOrReplaced) {
    await commitWrites(
      env,
      [
        buildSetWrite(
          env,
          rtdnLockPath,
          {
            messageId,
            userId: targetUid,
            category: "VOIDED_PURCHASE",
            playStatus: playGoneStatus,
            eventTimeMillis: sanitizedEventTime,
            status: "SUPERSEDED_IGNORED",
            processedAt: now,
          },
          true
        ),
      ],
      tx
    );
    return {
      success: true,
      processed: false,
      messageId,
      reason: "TOKEN_SUPERSEDED",
    };
  }

  const subscriptionType =
    (typeof tokenSnap?.data?.subscriptionType === "string" &&
      tokenSnap.data.subscriptionType.trim()) ||
    "";
  const effectiveExpiryOnWrite = Math.min(
    Number(tokenSnap?.data?.expiryTime || 0) > 0
      ? Number(tokenSnap.data.expiryTime)
      : now,
    now
  );

  const writes = [
    buildSetWrite(
      env,
      rtdnLockPath,
      {
        messageId,
        userId: targetUid,
        category: "VOIDED_PURCHASE",
        notificationType: -1,
        playStatus: playGoneStatus,
        fallback404Or410: true,
        subscriptionState: "SUBSCRIPTION_STATE_REVOKED",
        eventTimeMillis: sanitizedEventTime,
        status: "REVOKED",
        processedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      tokenLockPath,
      {
        userId: targetUid,
        packageName: expectedPackageName,
        expiryTime: effectiveExpiryOnWrite,
        subscriptionState: "SUBSCRIPTION_STATE_REVOKED",
        status: "SUBSCRIPTION_STATE_REVOKED",
        lastRtdnNotificationType: "VOIDED_PURCHASE",
        lastRtdnEventTimeMillis: sanitizedEventTime,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      `users/${targetUid}`,
      {
        isPremium: false,
        premiumStatus: false,
        premiumType: "",
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      `users/${targetUid}/private/details`,
      {
        userId: targetUid,
        premiumExpiryDate: effectiveExpiryOnWrite,
        updatedAt: now,
      },
      true
    ),
  ];

  if (subscriptionType) {
    writes.push(
      buildSetWrite(
        env,
        `users/${targetUid}/subscriptions/${subscriptionType}`,
        {
          userId: targetUid,
          packageName: expectedPackageName,
          subscriptionType,
          purchaseToken: cleanToken,
          expiryTime: effectiveExpiryOnWrite,
          isAutoRenewing: false,
          status: "SUBSCRIPTION_STATE_REVOKED",
          subscriptionState: "SUBSCRIPTION_STATE_REVOKED",
          verifiedByServer: true,
          updatedAt: now,
        },
        true
      )
    );
  }

  await commitWrites(env, writes, tx);

  return {
    success: true,
    processed: true,
    fallbackLookup: true,
    playStatus: playGoneStatus,
    messageId,
    userId: targetUid,
    notificationType: "VOIDED_PURCHASE",
    isPremium: false,
    status: "revoked",
    subscriptionState: "SUBSCRIPTION_STATE_REVOKED",
    expiryTime: effectiveExpiryOnWrite,
    isAutoRenewing: false,
  };
}

export async function handleGooglePlayRtdnWebhook(env, request, rawBodyOrParsed) {
  await verifyPubSubOidcToken(request, env);

  let parsedBody = rawBodyOrParsed;
  let safeMessageId = "";

  try {
    if (typeof rawBodyOrParsed === "string") {
      if (!rawBodyOrParsed.trim()) {
        throw new BillingHttpError(400, "Valid Pub/Sub JSON body is required.", "EMPTY_BODY");
      }
      try {
        parsedBody = JSON.parse(rawBodyOrParsed);
      } catch (_jsonErr) {
        throw new BillingHttpError(400, "Malformed JSON request body.", "MALFORMED_JSON");
      }
    }

    if (!parsedBody || typeof parsedBody !== "object" || Array.isArray(parsedBody)) {
      throw new BillingHttpError(400, "Valid Pub/Sub JSON envelope is required.", "INVALID_ENVELOPE");
    }

    const pubsubMessage = parsedBody.message;
    if (!pubsubMessage || typeof pubsubMessage !== "object" || Array.isArray(pubsubMessage)) {
      throw new BillingHttpError(400, "Missing Pub/Sub message object.", "MISSING_MESSAGE");
    }

    const messageId =
      typeof pubsubMessage.messageId === "string" ? pubsubMessage.messageId.trim() : "";
    if (!isSafeDocIdPart(messageId)) {
      throw new BillingHttpError(400, "Valid Pub/Sub message.messageId is required.", "INVALID_MESSAGE_ID");
    }
    safeMessageId = messageId;

    const now = Date.now();
    const rtdnLockPath = `system_locks/rtdn_${messageId}`;
    const existingMessageLock = await getDocument(env, rtdnLockPath);
    if (existingMessageLock?.data) {
      return {
        success: true,
        idempotent: true,
        processed: false,
        messageId,
        status: existingMessageLock.data.status || "ALREADY_PROCESSED",
      };
    }

    const notification = decodeBase64Json(pubsubMessage.data);
    if (!notification || typeof notification !== "object" || Array.isArray(notification)) {
      throw new BillingHttpError(
        400,
        "Decoded DeveloperNotification must be a JSON object.",
        "INVALID_NOTIFICATION_OBJECT"
      );
    }

    const expectedPackageName =
      (typeof env?.PACKAGE_NAME === "string" && env.PACKAGE_NAME.trim()) || DEFAULT_PACKAGE_NAME;
    const packageName =
      typeof notification.packageName === "string" ? notification.packageName.trim() : "";
    if (!packageName || packageName !== expectedPackageName) {
      throw new BillingHttpError(
        403,
        `Invalid RTDN packageName '${packageName.slice(0, 64)}'. Expected '${expectedPackageName}'.`,
        "PACKAGE_MISMATCH"
      );
    }

    if (notification.testNotification) {
      const testTx = await beginTransaction(env);
      const recheck = await getDocument(env, rtdnLockPath, testTx);
      if (recheck?.data) {
        return { success: true, idempotent: true, processed: false, messageId };
      }
      await commitWrites(
        env,
        [
          buildSetWrite(
            env,
            rtdnLockPath,
            {
              messageId,
              category: "TEST",
              status: "PROCESSED",
              processedAt: now,
            },
            true
          ),
        ],
        testTx
      );
      return {
        success: true,
        processed: true,
        messageId,
        category: "TEST",
      };
    }

    const subNotif = notification.subscriptionNotification;
    const voidedNotif = notification.voidedPurchaseNotification;
    const isVoidedPurchase = Boolean(voidedNotif && typeof voidedNotif === "object");

    if (!subNotif && !isVoidedPurchase) {
      await commitWrites(
        env,
        [
          buildSetWrite(
            env,
            rtdnLockPath,
            {
              messageId,
              category: "UNHANDLED",
              status: "UNHANDLED_IGNORED",
              processedAt: now,
            },
            true
          ),
        ]
      );
      return {
        success: true,
        processed: false,
        messageId,
        reason: "UNHANDLED_NOTIFICATION_TYPE",
      };
    }

    const rawToken = isVoidedPurchase
      ? voidedNotif.purchaseToken
      : subNotif?.purchaseToken;
    const cleanToken = typeof rawToken === "string" ? rawToken.trim() : "";
    if (!isValidPurchaseToken(cleanToken)) {
      throw new BillingHttpError(
        400,
        "RTDN payload missing valid purchaseToken.",
        "INVALID_PURCHASE_TOKEN"
      );
    }

    const notificationType = Number(subNotif?.notificationType || 0);
    const notificationLabel = isVoidedPurchase
      ? "VOIDED_PURCHASE"
      : RTDN_NOTIFICATION_LABELS[notificationType] || `UNKNOWN_${notificationType}`;
    const eventTimeMillis = Number(notification.eventTimeMillis || 0);
    const sanitizedEventTime = Number.isFinite(eventTimeMillis) && eventTimeMillis > 0 ? eventTimeMillis : now;

    // 1. Fetch authoritative state directly from Google Play subscriptionsv2.get
    let subV2;
    try {
      subV2 = await fetchGooglePlaySubscriptionV2(env, expectedPackageName, cleanToken);
    } catch (err) {
      const playGoneStatus = getPlayGoneStatus(err);
      if (isVoidedPurchase && playGoneStatus !== null) {
        return await handleVoidedPurchaseFallback(env, {
          messageId,
          rtdnLockPath,
          cleanToken,
          expectedPackageName,
          sanitizedEventTime,
          playGoneStatus,
          now,
        });
      }
      if (err instanceof BillingHttpError) throw err;
      throw new BillingHttpError(
        502,
        `Google Play RTDN verification failed: ${err?.message || "API error"}.`,
        "PLAY_API_UPSTREAM_ERROR"
      );
    }

    if (!subV2 || typeof subV2 !== "object") {
      throw new BillingHttpError(
        502,
        "Invalid response from Google Play Developer API.",
        "PLAY_API_INVALID_RESPONSE"
      );
    }

    if (subV2.packageName && subV2.packageName !== expectedPackageName) {
      throw new BillingHttpError(
        403,
        "Google Play purchase record package name mismatch.",
        "PACKAGE_MISMATCH"
      );
    }

    const lineItem = Array.isArray(subV2.lineItems) ? subV2.lineItems[0] : null;
    const productId = typeof lineItem?.productId === "string" ? lineItem.productId.trim() : "";
    const subscriptionType = PRODUCT_ID_TO_TYPE[productId.toLowerCase()];
    if (!productId || !subscriptionType) {
      throw new BillingHttpError(
        403,
        `Unrecognized Google Play productId '${productId}' in RTDN sync.`,
        "UNRECOGNIZED_PRODUCT"
      );
    }

    const linkedPurchaseToken =
      typeof subV2.linkedPurchaseToken === "string" ? subV2.linkedPurchaseToken.trim() : "";
    const hasLinkedToken =
      isValidPurchaseToken(linkedPurchaseToken) && linkedPurchaseToken !== cleanToken;

    // 2. Resolve Firebase UID ownership via system_locks + Play obfuscatedExternalAccountId
    const tokenLockPath = `system_locks/purchase_${cleanToken}`;
    const linkedLockPath = hasLinkedToken ? `system_locks/purchase_${linkedPurchaseToken}` : null;

    const [preTokenSnap, preLinkedSnap] = await Promise.all([
      getDocument(env, tokenLockPath),
      linkedLockPath ? getDocument(env, linkedLockPath) : Promise.resolve(null),
    ]);

    const extIds = subV2.externalAccountIdentifiers || {};
    const playAccountId = String(
      extIds.obfuscatedExternalAccountId ||
        extIds.obfuscatedExternalProfileId ||
        subV2.obfuscatedExternalAccountId ||
        ""
    ).trim();

    const existingLockOwner =
      (typeof preTokenSnap?.data?.userId === "string" && preTokenSnap.data.userId.trim()) ||
      (typeof preLinkedSnap?.data?.userId === "string" && preLinkedSnap.data.userId.trim()) ||
      "";

    if (existingLockOwner && playAccountId && existingLockOwner !== playAccountId) {
      throw new BillingHttpError(
        409,
        "RTDN purchase ownership mismatch between token lock and Google Play account identifier.",
        "OWNERSHIP_MISMATCH"
      );
    }

    const targetUid = existingLockOwner || playAccountId;
    if (!targetUid) {
      // Unknown purchase token not linked to any Firebase account — record audit lock and do not mutate
      const unknownTx = await beginTransaction(env);
      await commitWrites(
        env,
        [
          buildSetWrite(
            env,
            rtdnLockPath,
            {
              messageId,
              category: notificationLabel,
              status: "UNKNOWN_OWNER",
              processedAt: now,
            },
            true
          ),
        ],
        unknownTx
      );
      return {
        success: true,
        processed: false,
        messageId,
        reason: "UNKNOWN_PURCHASE_OWNER",
      };
    }

    const parsedPurchaseTime = subV2.startTime ? Date.parse(subV2.startTime) : now;
    const verifiedPurchaseTime =
      Number.isFinite(parsedPurchaseTime) && parsedPurchaseTime > 0 ? parsedPurchaseTime : now;
    const parsedExpiryTime = lineItem?.expiryTime ? Date.parse(lineItem.expiryTime) : NaN;
    const verifiedExpiryTime = Number.isFinite(parsedExpiryTime) ? parsedExpiryTime : 0;

    const rawSubscriptionState = String(subV2.subscriptionState || "");
    const acknowledgementState = String(subV2.acknowledgementState || "");
    const isForceRevoked = isVoidedPurchase || notificationType === 12;
    const effectiveSubscriptionState = isVoidedPurchase
      ? "SUBSCRIPTION_STATE_REVOKED"
      : notificationType === 12
      ? "SUBSCRIPTION_STATE_REVOKED"
      : rawSubscriptionState;

    const isEntitled =
      !isForceRevoked &&
      ENTITLED_PLAY_STATES.has(rawSubscriptionState) &&
      verifiedExpiryTime > now;

    const isAutoRenewing =
      !isEntitled || rawSubscriptionState === "SUBSCRIPTION_STATE_CANCELED"
        ? false
        : Boolean(lineItem?.autoRenewingPlan?.autoRenewEnabled);

    const tx = await beginTransaction(env);
    const txReads = [
      getDocument(env, rtdnLockPath, tx),
      getDocument(env, tokenLockPath, tx),
      getDocument(env, `users/${targetUid}`, tx),
      getDocument(env, `users/${targetUid}/private/details`, tx),
    ];
    if (linkedLockPath) {
      txReads.push(getDocument(env, linkedLockPath, tx));
    }
    const [msgLockSnap, tokenSnap, userSnap, privateSnap, linkedSnap] = await Promise.all(txReads);

    if (msgLockSnap?.data) {
      return {
        success: true,
        idempotent: true,
        processed: false,
        messageId,
        status: msgLockSnap.data.status || "ALREADY_PROCESSED",
      };
    }

    if (!userSnap?.data) {
      throw new BillingHttpError(
        404,
        "Target user profile not found for RTDN event.",
        "USER_NOT_FOUND"
      );
    }

    if (tokenSnap?.data?.userId && tokenSnap.data.userId !== targetUid) {
      throw new BillingHttpError(
        409,
        "Purchase token lock belongs to a different user.",
        "OWNERSHIP_MISMATCH"
      );
    }
    if (linkedSnap?.data?.userId && linkedSnap.data.userId !== targetUid) {
      throw new BillingHttpError(
        409,
        "Linked purchase token lock belongs to a different user.",
        "OWNERSHIP_MISMATCH"
      );
    }

  const lastRtdnEventTs = Number(tokenSnap?.data?.lastRtdnEventTimeMillis || 0);
  if (lastRtdnEventTs > 0 && sanitizedEventTime < lastRtdnEventTs) {
    await commitWrites(
      env,
      [
        buildSetWrite(
          env,
          rtdnLockPath,
          {
            messageId,
            userId: targetUid,
            category: notificationLabel,
            eventTimeMillis: sanitizedEventTime,
            status: "STALE_IGNORED",
            processedAt: now,
          },
          true
        ),
      ],
      tx
    );
    return {
      success: true,
      processed: false,
      messageId,
      reason: "STALE_EVENT",
    };
  }

  const currentStoredToken =
    typeof privateSnap?.data?.purchaseToken === "string"
      ? privateSnap.data.purchaseToken.trim()
      : "";
  const isSupersededToken =
    tokenSnap?.data?.status === "SUPERSEDED" ||
    (currentStoredToken.length > 0 && currentStoredToken !== cleanToken && !hasLinkedToken && !isEntitled);

  if (tokenSnap?.data?.status === "SUPERSEDED") {
    await commitWrites(
      env,
      [
        buildSetWrite(
          env,
          rtdnLockPath,
          {
            messageId,
            userId: targetUid,
            category: notificationLabel,
            eventTimeMillis: sanitizedEventTime,
            status: "SUPERSEDED_IGNORED",
            processedAt: now,
          },
          true
        ),
      ],
      tx
    );
    return {
      success: true,
      processed: false,
      messageId,
      reason: "TOKEN_SUPERSEDED",
    };
  }

  // Banned/suspended accounts never receive Premium access from renewal webhooks.
  const canGrantActive =
    isEntitled &&
    userSnap.data.isBanned !== true &&
    userSnap.data.isSuspended !== true;

  const userPath = `users/${targetUid}`;
  const privateDetailsPath = `users/${targetUid}/private/details`;
  const subPath = `users/${targetUid}/subscriptions/${subscriptionType}`;
  const effectiveExpiryOnWrite = canGrantActive
    ? verifiedExpiryTime
    : isForceRevoked
    ? Math.min(verifiedExpiryTime > 0 ? verifiedExpiryTime : now, now)
    : verifiedExpiryTime;

  const writes = [
    buildSetWrite(
      env,
      rtdnLockPath,
      {
        messageId,
        userId: targetUid,
        category: notificationLabel,
        notificationType: notificationType || (isVoidedPurchase ? -1 : 0),
        subscriptionState: effectiveSubscriptionState,
        eventTimeMillis: sanitizedEventTime,
        status: canGrantActive ? "ACTIVATED" : "REVOKED",
        processedAt: now,
      },
      true
    ),
  ];

  if (canGrantActive) {
    if (linkedLockPath) {
      writes.push(
        buildSetWrite(
          env,
          linkedLockPath,
          {
            userId: targetUid,
            status: "SUPERSEDED",
            supersededAt: now,
            updatedAt: now,
          },
          true
        )
      );
    }

    writes.push(
      buildSetWrite(
        env,
        tokenLockPath,
        {
          userId: targetUid,
          packageName: expectedPackageName,
          productId,
          subscriptionType,
          purchaseTime: verifiedPurchaseTime,
          expiryTime: effectiveExpiryOnWrite,
          subscriptionState: effectiveSubscriptionState,
          acknowledgementState,
          status: "ACTIVE",
          lastRtdnNotificationType: notificationLabel,
          lastRtdnEventTimeMillis: sanitizedEventTime,
          verifiedAt: now,
          updatedAt: now,
        },
        true
      ),
      buildSetWrite(
        env,
        userPath,
        {
          isPremium: true,
          premiumStatus: true,
          premiumType: subscriptionType,
          updatedAt: now,
        },
        true
      ),
      buildSetWrite(
        env,
        privateDetailsPath,
        {
          userId: targetUid,
          premiumExpiryDate: effectiveExpiryOnWrite,
          purchaseToken: cleanToken,
          updatedAt: now,
        },
        true
      ),
      buildSetWrite(
        env,
        subPath,
        {
          userId: targetUid,
          packageName: expectedPackageName,
          productId,
          subscriptionType,
          purchaseToken: cleanToken,
          purchaseTime: verifiedPurchaseTime,
          expiryTime: effectiveExpiryOnWrite,
          isAutoRenewing,
          subscriptionState: effectiveSubscriptionState,
          acknowledgementState,
          status: "ACTIVE",
          verifiedByServer: true,
          updatedAt: now,
        },
        true
      )
    );
  } else {
    // Only revoke user's top-level Premium flags if this token is NOT an older superseded token
    const isReplacingCurrentOrEmpty =
      !isSupersededToken && (!currentStoredToken || currentStoredToken === cleanToken || currentStoredToken === linkedPurchaseToken);

    writes.push(
      buildSetWrite(
        env,
        tokenLockPath,
        {
          userId: targetUid,
          packageName: expectedPackageName,
          productId,
          subscriptionType,
          expiryTime: effectiveExpiryOnWrite,
          subscriptionState: effectiveSubscriptionState,
          acknowledgementState,
          status: effectiveSubscriptionState || "INACTIVE",
          lastRtdnNotificationType: notificationLabel,
          lastRtdnEventTimeMillis: sanitizedEventTime,
          updatedAt: now,
        },
        true
      )
    );

    if (isReplacingCurrentOrEmpty) {
      writes.push(
        buildSetWrite(
          env,
          userPath,
          {
            isPremium: false,
            premiumStatus: false,
            premiumType: "",
            updatedAt: now,
          },
          true
        ),
        buildSetWrite(
          env,
          privateDetailsPath,
          {
            userId: targetUid,
            premiumExpiryDate: effectiveExpiryOnWrite,
            updatedAt: now,
          },
          true
        ),
        buildSetWrite(
          env,
          subPath,
          {
            userId: targetUid,
            packageName: expectedPackageName,
            productId,
            subscriptionType,
            purchaseToken: cleanToken,
            expiryTime: effectiveExpiryOnWrite,
            isAutoRenewing: false,
            status: effectiveSubscriptionState || "INACTIVE",
            subscriptionState: effectiveSubscriptionState || "INACTIVE",
            acknowledgementState,
            verifiedByServer: true,
            updatedAt: now,
          },
          true
        )
      );
    }
  }

  await commitWrites(env, writes, tx);

  return {
    success: true,
    processed: true,
    messageId,
    userId: targetUid,
    notificationType: notificationLabel,
    isPremium: canGrantActive,
    status: canGrantActive ? "active" : "revoked",
    subscriptionState: effectiveSubscriptionState,
    expiryTime: effectiveExpiryOnWrite,
    isAutoRenewing,
  };
  } catch (err) {
    // Distinguish permanent invalid post-auth Pub/Sub events vs temporary upstream/Firestore/network failures.
    const isPermanent =
      err instanceof BillingHttpError &&
      err.statusCode >= 400 &&
      err.statusCode < 500;
    if (!isPermanent) {
      if (err instanceof BillingHttpError && err.statusCode >= 500) {
        throw err;
      }
      throw new BillingHttpError(
        503,
        `Temporary RTDN processing failure: ${err?.message || "service unavailable"}.`,
        "TEMPORARY_RTDN_FAILURE"
      );
    }

    const permanentReason = err.code || `PERMANENT_HTTP_${err.statusCode}`;
    if (safeMessageId) {
      const lockPath = `system_locks/rtdn_${safeMessageId}`;
      try {
        await commitWrites(env, [
          buildSetWrite(
            env,
            lockPath,
            {
              messageId: safeMessageId,
              status: "PERMANENT_REJECTED",
              reason: permanentReason,
              error: String(err.message || "Invalid RTDN payload").slice(0, 300),
              processedAt: Date.now(),
            },
            true
          ),
        ]);
      } catch (auditErr) {
        // Temporary Firestore outage while writing audit lock -> preserve retry behavior
        throw new BillingHttpError(
          503,
          `Temporary Firestore error recording permanent RTDN lock: ${auditErr?.message || "unavailable"}`,
          "TEMPORARY_RTDN_FAILURE"
        );
      }
    }

    return {
      success: true,
      processed: false,
      acked: true,
      permanentError: true,
      messageId: safeMessageId,
      reason: permanentReason,
      error: err.message,
    };
  }
}
