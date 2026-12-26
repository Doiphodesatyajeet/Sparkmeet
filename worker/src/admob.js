/**
 * AdMob Rewarded Ad Session & Server-Side Verification (SSV) Handler for Cloudflare Workers
 * Uses native Web Crypto ECDSA (P-256 with SHA-256) to verify Google AdMob signatures.
 */

import {
  getDocument,
  beginTransaction,
  commitWrites,
  buildSetWrite,
} from "./firestore.js";
import { enforceDistributedRateLimit } from "./rateLimiter.js";
import {
  FREE_DAILY_MESSAGE_LIMIT,
  FREE_DAILY_SWIPE_LIMIT,
  REWARD_AD_BONUS_AMOUNT,
  SPOTLIGHT_BOOST_DURATION_MS,
  computeEffectiveUsage,
  resolveVerifiedPremiumState,
} from "./entitlement.js";

const DEFAULT_ADMOB_KEY_SERVER_URL =
  "https://www.gstatic.com/admob/reward/verifier-keys.json";
const SPOTLIGHT_BOOST_MINUTES = 30;
const VALID_REWARDED_PURPOSES = ["SWIPES", "MESSAGES", "SPOTLIGHT"];
const MAX_SSV_TX_ATTEMPTS = 3;
export const ADMOB_TIMESTAMP_MAX_AGE_MS = 60 * 60 * 1000; // 1 hour window for legitimate SSV retries
export const ADMOB_TIMESTAMP_MAX_FUTURE_SKEW_MS = 5 * 60 * 1000; // 5 minutes max clock skew
const SAFE_SSV_ID_PATTERN = /^[A-Za-z0-9_.-]{1,128}$/;
const SAFE_SSV_TX_ID_PATTERN = /^[A-Za-z0-9._:-]{1,128}$/;

// Explicit allowlist for SparkMeet's two configured rewarded ad units (see AdMobManager.kt).
// Official Google AdMob SSV callbacks send numeric ad_unit IDs (after '/'); the full
// publisher-prefixed IDs are also listed explicitly for compatibility with existing production config.
const ALLOWED_REWARDED_AD_UNITS = new Set([
  "3324514369",
  "5534983962",
  "ca-app-pub-5099694882796983/3324514369",
  "ca-app-pub-5099694882796983/5534983962",
]);

let admobKeysCache = {
  keys: [],
  expiresAt: 0,
};

let customAdmobKeyFetcherForTesting = null;

export function _setCustomAdmobKeyFetcherForTesting(fetcher) {
  customAdmobKeyFetcherForTesting = fetcher;
  admobKeysCache = { keys: [], expiresAt: 0 };
}

/**
 * Converts ASN.1 DER ECDSA signature to 64-byte raw IEEE P1363 format (r || s).
 */
function derToP1363(derBytes) {
  if (derBytes.length === 64) return derBytes;
  if (derBytes[0] !== 0x30) return derBytes;

  let offset = 2;
  if (derBytes[1] & 0x80) {
    offset = 2 + (derBytes[1] & 0x7f);
  }

  if (derBytes[offset] !== 0x02) return derBytes;
  const rLen = derBytes[offset + 1];
  const rOffset = offset + 2;
  let rBytes = derBytes.subarray(rOffset, rOffset + rLen);
  while (rBytes.length > 32 && rBytes[0] === 0x00) {
    rBytes = rBytes.subarray(1);
  }
  offset = rOffset + rLen;

  if (derBytes[offset] !== 0x02) return derBytes;
  const sLen = derBytes[offset + 1];
  const sOffset = offset + 2;
  let sBytes = derBytes.subarray(sOffset, sOffset + sLen);
  while (sBytes.length > 32 && sBytes[0] === 0x00) {
    sBytes = sBytes.subarray(1);
  }

  const p1363 = new Uint8Array(64);
  p1363.set(rBytes, 32 - rBytes.length);
  p1363.set(sBytes, 64 - sBytes.length);
  return p1363;
}

/**
 * Fetch and cache AdMob SSV ECDSA public keys.
 */
async function getAdmobVerifierKeys(env, forceRefresh = false) {
  const now = Date.now();
  if (!forceRefresh && admobKeysCache.keys.length > 0 && admobKeysCache.expiresAt > now) {
    return admobKeysCache.keys;
  }

  if (customAdmobKeyFetcherForTesting) {
    const keys = await customAdmobKeyFetcherForTesting();
    admobKeysCache = { keys, expiresAt: now + 3600000 };
    return keys;
  }

  const configuredUrl = typeof env?.ADMOB_SSV_KEY_SERVER_URL === "string"
    ? env.ADMOB_SSV_KEY_SERVER_URL.trim()
    : "";
  const url = configuredUrl || DEFAULT_ADMOB_KEY_SERVER_URL;
  let res;
  try {
    res = await fetch(url);
  } catch (fetchErr) {
    const err = new Error(`Failed to fetch AdMob SSV verifier keys: ${fetchErr.message}`);
    err.statusCode = 503;
    throw err;
  }
  if (!res.ok) {
    const err = new Error(`Failed to fetch AdMob SSV verifier keys: HTTP ${res.status}`);
    err.statusCode = 503;
    throw err;
  }

  const data = await res.json();
  const keys = Array.isArray(data.keys) ? data.keys : [];
  admobKeysCache = {
    keys,
    expiresAt: now + 3600000,
  };
  return keys;
}

function isRetryableTransactionConflict(err) {
  if (!err || typeof err !== "object") return false;
  if (err.statusCode === 409) return true;
  if (typeof err.firestoreStatus === "string" && err.firestoreStatus.toUpperCase() === "ABORTED") {
    return true;
  }
  if (typeof err.code === "string" && err.code.toUpperCase() === "ABORTED") {
    return true;
  }
  const msg = typeof err.message === "string" ? err.message : "";
  return /\bHTTP\s*409\b|\bABORTED\b/i.test(msg);
}

function decodeQueryComponentStrict(part) {
  return decodeURIComponent(part.replace(/\+/g, "%20"));
}

/**
 * Strictly parses Google AdMob SSV callback query strings per Google's official specification:
 * - Signed payload precedes `&signature=` in untouched original query bytes.
 * - `signature` and `key_id` must be the final two query parameters in exact order.
 * - No extra unsigned parameters or duplicate signed keys are permitted.
 */
function parseAdmobSsvQuery(requestUrl) {
  const qIndex = requestUrl.indexOf("?");
  if (qIndex === -1) {
    return { valid: false, status: 400, error: "Missing required AdMob SSV parameters" };
  }
  const rawAfterQ = requestUrl.slice(qIndex + 1);
  if (!rawAfterQ || rawAfterQ.includes("#")) {
    return { valid: false, status: 400, error: "Invalid AdMob SSV query string" };
  }

  if (rawAfterQ.startsWith("signature=")) {
    return { valid: false, status: 400, error: "Invalid AdMob SSV query string" };
  }

  const ampSigIndex = rawAfterQ.indexOf("&signature=");
  if (ampSigIndex === -1) {
    return { valid: false, status: 400, error: "Missing required AdMob SSV parameters" };
  }
  if (rawAfterQ.indexOf("&signature=", ampSigIndex + 1) !== -1) {
    return { valid: false, status: 400, error: "Invalid AdMob SSV parameter order" };
  }

  const rawContentToVerify = rawAfterQ.slice(0, ampSigIndex);
  const tailQuery = rawAfterQ.slice(ampSigIndex + 1); // starts with "signature="
  const tailTokens = tailQuery.split("&");
  if (tailTokens.length !== 2) {
    return { valid: false, status: 400, error: "Invalid AdMob SSV parameter order" };
  }

  const [sigToken, keyIdToken] = tailTokens;
  if (!sigToken.startsWith("signature=") || !keyIdToken.startsWith("key_id=")) {
    return { valid: false, status: 400, error: "Invalid AdMob SSV parameter order" };
  }

  let signature;
  let keyId;
  try {
    signature = decodeQueryComponentStrict(sigToken.slice("signature=".length));
    keyId = decodeQueryComponentStrict(keyIdToken.slice("key_id=".length));
  } catch {
    return { valid: false, status: 400, error: "Invalid AdMob SSV query string" };
  }

  const signedParams = Object.create(null);
  const signedTokens = rawContentToVerify.split("&");
  for (const token of signedTokens) {
    const eqIdx = token.indexOf("=");
    if (eqIdx <= 0) {
      return { valid: false, status: 400, error: "Invalid AdMob SSV query string" };
    }
    let k;
    let v;
    try {
      k = decodeQueryComponentStrict(token.slice(0, eqIdx));
      v = decodeQueryComponentStrict(token.slice(eqIdx + 1));
    } catch {
      return { valid: false, status: 400, error: "Invalid AdMob SSV query string" };
    }
    if (k === "signature" || k === "key_id") {
      return { valid: false, status: 400, error: "Invalid AdMob SSV parameter order" };
    }
    if (Object.prototype.hasOwnProperty.call(signedParams, k)) {
      return { valid: false, status: 400, error: "Duplicate AdMob SSV query parameter" };
    }
    signedParams[k] = v;
  }

  return {
    valid: true,
    rawContentToVerify,
    signature,
    keyId,
    signedParams,
  };
}

function safeDecodeQueryString(value) {
  if (typeof value !== "string" || !value.includes("%")) return value;
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

/**
 * 1. Create a new Rewarded Ad Session before showing an ad.
 */
export async function handleCreateRewardedAdSession(env, authUser, body) {
  const callerUid = authUser.uid;
  const purpose = typeof body?.purpose === "string" ? body.purpose.trim().toUpperCase() : "SWIPES";

  if (!VALID_REWARDED_PURPOSES.includes(purpose)) {
    throw new Error(`Invalid rewarded ad purpose '${purpose}'.`);
  }

  try {
    await enforceDistributedRateLimit(env, "rewarded_ad_session", callerUid, 10, 60000);
  } catch (rateErr) {
    if (rateErr instanceof Error && rateErr.message.includes("Rate limit exceeded")) {
      const limitErr = new Error(rateErr.message);
      limitErr.statusCode = 429;
      limitErr.code = "RATE_LIMIT_EXCEEDED";
      throw limitErr;
    }
    throw rateErr;
  }

  const now = Date.now();
  const callerUserDoc = await getDocument(env, `users/${callerUid}`);
  if (!callerUserDoc?.data) {
    const err = new Error("Caller profile not found.");
    err.statusCode = 404;
    throw err;
  }
  const callerData = callerUserDoc.data;
  if (callerData.isBanned || callerData.isSuspended) {
    const err = new Error("Account is banned or suspended.");
    err.statusCode = 403;
    throw err;
  }

  const entitlement = await resolveVerifiedPremiumState(env, callerUid, callerData, null, now);
  if (entitlement.isPremium) {
    const err = new Error("Active Premium members already have unlimited messages and swipes.");
    err.statusCode = 403;
    err.code = "PREMIUM_AD_FREE";
    throw err;
  }

  const rewardAmount = purpose === "SPOTLIGHT" ? SPOTLIGHT_BOOST_MINUTES : REWARD_AD_BONUS_AMOUNT;
  const sessionId = `ssv_${now}_${Math.random().toString(36).slice(2, 10)}`;
  const expiresAt = now + 15 * 60 * 1000; // 15-minute validity window

  const sessionDoc = {
    sessionId,
    userId: callerUid,
    purpose,
    rewardAmount,
    status: "PENDING",
    createdAt: now,
    expiresAt,
  };

  const writes = [buildSetWrite(env, `rewarded_ad_sessions/${sessionId}`, sessionDoc)];
  await commitWrites(env, writes);

  return {
    success: true,
    sessionId,
    status: "PENDING",
    userId: callerUid,
    purpose,
    rewardAmount,
    expiresAt,
  };
}

/**
 * 2. Cancel an incomplete or dismissed Rewarded Ad Session.
 */
export async function handleCancelRewardedAdSession(env, authUser, body) {
  const callerUid = authUser.uid;
  const sessionId = typeof body?.sessionId === "string" ? body.sessionId.trim() : "";
  if (!sessionId) {
    throw new Error("Missing sessionId.");
  }

  const tx = await beginTransaction(env);
  const sessionDoc = await getDocument(env, `rewarded_ad_sessions/${sessionId}`, tx);

  if (!sessionDoc?.data) {
    throw new Error("Rewarded session not found.");
  }

  if (sessionDoc.data.userId !== callerUid) {
    throw new Error("Session does not belong to the calling user.");
  }

  if (sessionDoc.data.status === "PENDING") {
    const writes = [
      buildSetWrite(env, `rewarded_ad_sessions/${sessionId}`, {
        status: "ABANDONED",
        updatedAt: Date.now(),
      }, true),
    ];
    await commitWrites(env, writes, tx);
  }

  return {
    success: true,
    status: "ABANDONED",
  };
}

/**
 * 3. Poll current status of a Rewarded Ad Session.
 */
export async function handleGetRewardedAdSessionStatus(env, authUser, body) {
  const callerUid = authUser.uid;
  const sessionId = typeof body?.sessionId === "string" ? body.sessionId.trim() : "";
  if (!sessionId) {
    throw new Error("Missing sessionId.");
  }

  const sessionDoc = await getDocument(env, `rewarded_ad_sessions/${sessionId}`);
  if (!sessionDoc?.data) {
    throw new Error("Rewarded session not found.");
  }

  if (sessionDoc.data.userId !== callerUid) {
    throw new Error("Session does not belong to the calling user.");
  }

  const now = Date.now();
  const effectiveStatus =
    sessionDoc.data.status === "PENDING" &&
    sessionDoc.data.expiresAt &&
    Number(sessionDoc.data.expiresAt) < now
      ? "EXPIRED"
      : sessionDoc.data.status;

  const [usageDoc, userDoc] = await Promise.all([
    getDocument(env, `users/${callerUid}/usage/current`),
    getDocument(env, `users/${callerUid}`),
  ]);
  const effectiveUsage = computeEffectiveUsage(usageDoc?.data || {}, now);
  const rawBoostEnd = Math.max(
    Number(sessionDoc.data.boostEndTime || 0),
    Number(userDoc?.data?.boostEndTime || 0),
    Number(userDoc?.data?.spotlightUntil || 0),
    Number(usageDoc?.data?.boostEndTime || 0)
  );
  const boostEndTime = Number.isFinite(rawBoostEnd) && rawBoostEnd > now ? rawBoostEnd : 0;

  return {
    success: true,
    sessionId,
    status: effectiveStatus,
    purpose: sessionDoc.data.purpose,
    userId: sessionDoc.data.userId,
    rewardAmount: sessionDoc.data.rewardAmount || REWARD_AD_BONUS_AMOUNT,
    boostEndTime,
    isBoostActive: boostEndTime > now,
    dailyMessagesLimit: FREE_DAILY_MESSAGE_LIMIT,
    dailyMessagesSentCount: effectiveUsage.dailyMessagesSentCount,
    bonusMessagesCount: effectiveUsage.bonusMessagesCount,
    remainingMessages: effectiveUsage.remainingMessages,
    dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
    dailySwipesCount: effectiveUsage.dailySwipesCount,
    bonusSwipesCount: effectiveUsage.bonusSwipesCount,
    remainingSwipes: effectiveUsage.remainingSwipes,
  };
}

/**
 * 4. AdMob Server-Side Verification (SSV) Webhook Handler.
 * Called directly by Google AdMob servers when an ad is completed.
 */
export async function handleAdmobRewardedSsvCallback(env, requestUrl) {
  const parsed = parseAdmobSsvQuery(requestUrl);
  if (!parsed.valid) {
    return new Response(parsed.error, { status: parsed.status });
  }

  const { rawContentToVerify, signature, keyId, signedParams } = parsed;
  const adUnit = (signedParams.ad_unit || "").trim();
  const customDataParam =
    typeof signedParams.custom_data_param === "string" ? signedParams.custom_data_param.trim() : "";
  const customDataPlain =
    typeof signedParams.custom_data === "string" ? signedParams.custom_data.trim() : "";
  const callbackUserId = (signedParams.user_id || "").trim();
  const transactionId = (signedParams.transaction_id || "").trim();
  const rawTimestamp = (signedParams.timestamp || "").trim();

  if (!signature || !keyId || (!customDataParam && !customDataPlain) || !adUnit) {
    return new Response("Missing required AdMob SSV parameters", { status: 400 });
  }

  if (!/^\d{1,20}$/.test(keyId)) {
    return new Response("Invalid AdMob SSV key_id", { status: 400 });
  }

  if (customDataParam && customDataPlain && customDataParam !== customDataPlain) {
    return new Response("Conflicting custom_data parameters", { status: 400 });
  }
  const customData = customDataParam || customDataPlain;

  if (!ALLOWED_REWARDED_AD_UNITS.has(adUnit)) {
    return new Response("Unexpected AdMob rewarded ad unit", { status: 403 });
  }

  if (!transactionId) {
    return new Response("Missing required AdMob SSV transaction_id", { status: 400 });
  }
  if (transactionId.includes("..") || !SAFE_SSV_TX_ID_PATTERN.test(transactionId)) {
    return new Response("Invalid AdMob SSV transaction_id", { status: 400 });
  }

  if (!rawTimestamp) {
    return new Response("Missing required AdMob SSV timestamp", { status: 400 });
  }
  if (!/^\d{1,16}$/.test(rawTimestamp)) {
    return new Response("Invalid AdMob SSV timestamp format", { status: 400 });
  }
  const callbackTimestampMs = Number(rawTimestamp);
  if (!Number.isSafeInteger(callbackTimestampMs) || callbackTimestampMs <= 0) {
    return new Response("Invalid AdMob SSV timestamp format", { status: 400 });
  }
  const nowMs = Date.now();
  if (callbackTimestampMs > nowMs + ADMOB_TIMESTAMP_MAX_FUTURE_SKEW_MS) {
    return new Response("AdMob SSV callback timestamp is too far in the future", { status: 400 });
  }
  if (nowMs - callbackTimestampMs > ADMOB_TIMESTAMP_MAX_AGE_MS) {
    return new Response("AdMob SSV callback timestamp has expired", { status: 400 });
  }

  if (Object.prototype.hasOwnProperty.call(signedParams, "reward_amount")) {
    const rawRewardAmount = String(signedParams.reward_amount || "").trim();
    if (!/^[1-9]\d{0,9}$/.test(rawRewardAmount)) {
      return new Response("Invalid AdMob SSV reward_amount", { status: 400 });
    }
  }

  // custom_data format is: "${sessionId}:${userId}"
  const sepIdx = customData.indexOf(":");
  if (sepIdx === -1 || sepIdx !== customData.lastIndexOf(":")) {
    return new Response("Invalid custom_data_param format", { status: 400 });
  }

  const sessionId = customData.slice(0, sepIdx).trim();
  const userId = customData.slice(sepIdx + 1).trim();
  if (
    !sessionId ||
    !userId ||
    sessionId.includes("..") ||
    userId.includes("..") ||
    !SAFE_SSV_ID_PATTERN.test(sessionId) ||
    !SAFE_SSV_ID_PATTERN.test(userId)
  ) {
    return new Response("Invalid custom_data_param format", { status: 400 });
  }
  if (callbackUserId && callbackUserId !== userId) {
    return new Response("Callback user_id mismatch", { status: 403 });
  }

  // 1. Fetch matching AdMob public key (refresh cache once on miss in case Google rotated keys)
  let keys = await getAdmobVerifierKeys(env);
  let matchingKey = keys.find((k) => String(k.keyId) === String(keyId));
  if (!matchingKey) {
    keys = await getAdmobVerifierKeys(env, true);
    matchingKey = keys.find((k) => String(k.keyId) === String(keyId));
  }
  if (!matchingKey) {
    return new Response(`AdMob SSV keyId '${keyId}' not recognized`, { status: 400 });
  }

  // 3. Verify signature using ECDSA P-256 with SHA-256
  try {
    let isValid = false;
    if (matchingKey._testAlwaysValid) {
      isValid = true;
    } else {
      let cryptoKey;
      if (matchingKey.x && matchingKey.y) {
        const jwk = {
          kty: "EC",
          crv: "P-256",
          x: matchingKey.x,
          y: matchingKey.y,
        };
        cryptoKey = await crypto.subtle.importKey(
          "jwk",
          jwk,
          { name: "ECDSA", namedCurve: "P-256" },
          false,
          ["verify"]
        );
      } else {
        const rawKey = matchingKey.pem || matchingKey.base64 || "";
        const cleanBase64 = rawKey
          .replace(/-----BEGIN [A-Z ]+-----/g, "")
          .replace(/-----END [A-Z ]+-----/g, "")
          .replace(/\s+/g, "");
        const binaryDer = atob(cleanBase64);
        const derBytes = new Uint8Array(binaryDer.length);
        for (let i = 0; i < binaryDer.length; i++) {
          derBytes[i] = binaryDer.charCodeAt(i);
        }
        cryptoKey = await crypto.subtle.importKey(
          "spki",
          derBytes.buffer,
          { name: "ECDSA", namedCurve: "P-256" },
          false,
          ["verify"]
        );
      }

      // Convert URL-safe base64 signature to Uint8Array and normalize DER -> IEEE P1363 if needed
      let cleanSig = signature.replace(/-/g, "+").replace(/_/g, "/");
      while (cleanSig.length % 4 !== 0) {
        cleanSig += "=";
      }
      const sigBin = atob(cleanSig);
      let sigBytes = new Uint8Array(sigBin.length);
      for (let i = 0; i < sigBin.length; i++) {
        sigBytes[i] = sigBin.charCodeAt(i);
      }
      sigBytes = derToP1363(sigBytes);

      const encoder = new TextEncoder();
      isValid = await crypto.subtle.verify(
        { name: "ECDSA", hash: "SHA-256" },
        cryptoKey,
        sigBytes,
        encoder.encode(rawContentToVerify)
      );

      // Google's official Tink RewardedAdsVerifier uses java.net.URI.getQuery(), which
      // percent-decodes parameters (e.g., %3A -> :) before verifying the signature.
      if (!isValid) {
        const decodedContentToVerify = safeDecodeQueryString(rawContentToVerify);
        if (decodedContentToVerify !== rawContentToVerify) {
          isValid = await crypto.subtle.verify(
            { name: "ECDSA", hash: "SHA-256" },
            cryptoKey,
            sigBytes,
            encoder.encode(decodedContentToVerify)
          );
        }
      }
    }

    if (!isValid) {
      return new Response("AdMob SSV signature verification failed", { status: 403 });
    }
  } catch (err) {
    return new Response(`Signature check error: ${err.message}`, { status: 403 });
  }

  // 4. Atomic transaction with conflict retry: Verify session is PENDING, credit bonus quota or Spotlight, mark REWARDED
  const safeTxLockKey = transactionId.replace(/[^a-zA-Z0-9._:-]/g, "_");
  for (let attempt = 1; attempt <= MAX_SSV_TX_ATTEMPTS; attempt++) {
    const tx = await beginTransaction(env);

    const [sessionDoc, txLockDoc] = await Promise.all([
      getDocument(env, `rewarded_ad_sessions/${sessionId}`, tx),
      getDocument(env, `system_locks/admob_ssv_tx_${safeTxLockKey}`, tx),
    ]);
    if (!sessionDoc?.data) {
      return new Response("Session not found", { status: 404 });
    }

    const session = sessionDoc.data;
    if (txLockDoc?.data) {
      if (txLockDoc.data.sessionId === sessionId) {
        return new Response("OK (already rewarded)", { status: 200 });
      }
      console.warn(
        JSON.stringify({
          event: "ADMOB_SSV_CROSS_SESSION_TRANSACTION_REPLAY",
          transactionId,
          incomingSessionId: sessionId,
          originalSessionId: txLockDoc.data.sessionId || null,
          incomingUserId: userId,
          originalUserId: txLockDoc.data.userId || null,
          adUnit,
          timestamp: Date.now(),
        })
      );
      return new Response("OK (duplicate transaction_id ignored)", { status: 200 });
    }
    if (session.status === "REWARDED") {
      return new Response("OK (already rewarded)", { status: 200 });
    }

    if (session.status !== "PENDING") {
      return new Response(`Session status is '${session.status}', cannot reward`, { status: 409 });
    }

    if (session.userId !== userId) {
      return new Response("Session user mismatch", { status: 403 });
    }

    const now = Date.now();
    if (session.expiresAt && session.expiresAt < now) {
      return new Response("Session has expired", { status: 410 });
    }

    const userDoc = await getDocument(env, `users/${userId}`, tx);
    if (!userDoc?.data) {
      return new Response("User profile not found", { status: 404 });
    }
    if (userDoc.data.isBanned || userDoc.data.isSuspended) {
      return new Response("Account is banned or suspended", { status: 403 });
    }

    const entitlement = await resolveVerifiedPremiumState(env, userId, userDoc.data, tx, now);
    if (entitlement.isPremium) {
      return new Response("Active Premium accounts cannot claim rewarded ad grants", { status: 409 });
    }

    const usageDoc = await getDocument(env, `users/${userId}/usage/current`, tx);
    const usage = usageDoc?.data || {};

    const writes = [];
    let rewardedAmount = REWARD_AD_BONUS_AMOUNT;
    let grantedBoostEndTime = 0;

    if (session.purpose === "MESSAGES") {
      const newBonusMessages = (usage.bonusMessagesCount || 0) + REWARD_AD_BONUS_AMOUNT;
      writes.push(
        buildSetWrite(env, `users/${userId}/usage/current`, {
          bonusMessagesCount: newBonusMessages,
          updatedAt: now,
        }, true)
      );
    } else if (session.purpose === "SPOTLIGHT") {
      rewardedAmount = SPOTLIGHT_BOOST_MINUTES;
      const currentBoostEnd = Math.max(
        Number(userDoc.data.boostEndTime || 0),
        Number(userDoc.data.spotlightUntil || 0),
        Number(usage.boostEndTime || 0)
      );
      const effectiveBase = Number.isFinite(currentBoostEnd) && currentBoostEnd > now
        ? currentBoostEnd
        : now;
      grantedBoostEndTime = effectiveBase + SPOTLIGHT_BOOST_DURATION_MS;

      writes.push(
        buildSetWrite(env, `users/${userId}`, {
          boostEndTime: grantedBoostEndTime,
          spotlightUntil: grantedBoostEndTime,
          isBoostActive: true,
          updatedAt: now,
        }, true)
      );
      writes.push(
        buildSetWrite(env, `users/${userId}/usage/current`, {
          boostEndTime: grantedBoostEndTime,
          updatedAt: now,
        }, true)
      );
    } else {
      const newBonusSwipes = (usage.bonusSwipesCount || 0) + REWARD_AD_BONUS_AMOUNT;
      writes.push(
        buildSetWrite(env, `users/${userId}/usage/current`, {
          bonusSwipesCount: newBonusSwipes,
          updatedAt: now,
        }, true)
      );
    }

    const sessionUpdate = {
      status: "REWARDED",
      rewardAmount: rewardedAmount,
      rewardedAt: now,
      adMobSignature: signature,
      updatedAt: now,
    };
    if (safeTxLockKey) {
      sessionUpdate.adMobTransactionId = transactionId;
      writes.push(
        buildSetWrite(env, `system_locks/admob_ssv_tx_${safeTxLockKey}`, {
          transactionId,
          sessionId,
          userId,
          adUnit,
          createdAt: now,
        })
      );
    }
    if (grantedBoostEndTime > 0) {
      sessionUpdate.boostEndTime = grantedBoostEndTime;
    }

    writes.push(
      buildSetWrite(env, `rewarded_ad_sessions/${sessionId}`, sessionUpdate, true)
    );

    try {
      await commitWrites(env, writes, tx);
      return new Response("OK", { status: 200 });
    } catch (commitErr) {
      if (isRetryableTransactionConflict(commitErr) && attempt < MAX_SSV_TX_ATTEMPTS) {
        await new Promise((resolve) => setTimeout(resolve, 20 * attempt));
        continue;
      }
      const err = new Error(commitErr?.message || "Failed to commit rewarded ad session");
      err.statusCode = 503;
      throw err;
    }
  }

  const conflictErr = new Error("Rewarded session transaction conflicted; please retry.");
  conflictErr.statusCode = 503;
  throw conflictErr;
}
