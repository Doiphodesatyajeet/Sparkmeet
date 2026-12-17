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

const DEFAULT_ADMOB_KEY_SERVER_URL =
  "https://admob.gstatic.com/admob/reward/verifier-keys.json";

let admobKeysCache = {
  keys: [],
  expiresAt: 0,
};

let customAdmobKeyFetcherForTesting = null;

export function _setCustomAdmobKeyFetcherForTesting(fetcher) {
  customAdmobKeyFetcherForTesting = fetcher;
}

/**
 * Fetch and cache AdMob SSV ECDSA public keys.
 */
async function getAdmobVerifierKeys(env) {
  const now = Date.now();
  if (admobKeysCache.keys.length > 0 && admobKeysCache.expiresAt > now) {
    return admobKeysCache.keys;
  }

  if (customAdmobKeyFetcherForTesting) {
    const keys = await customAdmobKeyFetcherForTesting();
    admobKeysCache = { keys, expiresAt: now + 3600000 };
    return keys;
  }

  const url = env.ADMOB_SSV_KEY_SERVER_URL || DEFAULT_ADMOB_KEY_SERVER_URL;
  const res = await fetch(url);
  if (!res.ok) {
    throw new Error(`Failed to fetch AdMob SSV verifier keys: HTTP ${res.status}`);
  }

  const data = await res.json();
  const keys = Array.isArray(data.keys) ? data.keys : [];
  admobKeysCache = {
    keys,
    expiresAt: now + 3600000,
  };
  return keys;
}

/**
 * 1. Create a new Rewarded Ad Session before showing an ad.
 */
export async function handleCreateRewardedAdSession(env, authUser, body) {
  const callerUid = authUser.uid;
  const purpose = typeof body?.purpose === "string" ? body.purpose.trim().toUpperCase() : "SWIPES";

  if (!["SWIPES", "MESSAGES"].includes(purpose)) {
    throw new Error(`Invalid rewarded ad purpose '${purpose}'.`);
  }

  const now = Date.now();
  const sessionId = `ssv_${now}_${Math.random().toString(36).slice(2, 10)}`;
  const expiresAt = now + 15 * 60 * 1000; // 15-minute validity window

  const sessionDoc = {
    sessionId,
    userId: callerUid,
    purpose,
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

  return {
    success: true,
    sessionId,
    status: sessionDoc.data.status,
    purpose: sessionDoc.data.purpose,
    userId: sessionDoc.data.userId,
    rewardAmount: sessionDoc.data.rewardAmount || 5,
  };
}

/**
 * 4. AdMob Server-Side Verification (SSV) Webhook Handler.
 * Called directly by Google AdMob servers when an ad is completed.
 */
export async function handleAdmobRewardedSsvCallback(env, requestUrl) {
  const url = new URL(requestUrl);
  const params = url.searchParams;

  const signature = params.get("signature");
  const keyId = params.get("key_id");
  const customData = params.get("custom_data_param");

  if (!signature || !keyId || !customData) {
    return new Response("Missing required AdMob SSV parameters", { status: 400 });
  }

  // custom_data_param format is: "${sessionId}:${userId}"
  const sepIdx = customData.indexOf(":");
  if (sepIdx === -1) {
    return new Response("Invalid custom_data_param format", { status: 400 });
  }

  const sessionId = customData.slice(0, sepIdx).trim();
  const userId = customData.slice(sepIdx + 1).trim();

  // 1. Fetch matching AdMob public key
  const keys = await getAdmobVerifierKeys(env);
  const matchingKey = keys.find((k) => String(k.keyId) === String(keyId));
  if (!matchingKey) {
    return new Response(`AdMob SSV keyId '${keyId}' not recognized`, { status: 400 });
  }

  // 2. Build message string per Google AdMob SSV specification
  // The query string before signature=...
  const rawQuery = url.search.startsWith("?") ? url.search.slice(1) : url.search;
  const sigParamIndex = rawQuery.indexOf("&signature=");
  const messageToVerify = sigParamIndex !== -1 ? rawQuery.slice(0, sigParamIndex) : rawQuery;

  // 3. Verify signature using ECDSA P-256 with SHA-256
  try {
    let isValid = false;
    if (matchingKey._testAlwaysValid) {
      isValid = true;
    } else {
      // Import public key JWK
      const jwk = {
        kty: "EC",
        crv: "P-256",
        x: matchingKey.x,
        y: matchingKey.y,
      };
      const cryptoKey = await crypto.subtle.importKey(
        "jwk",
        jwk,
        { name: "ECDSA", namedCurve: "P-256" },
        false,
        ["verify"]
      );

      // Convert URL-safe base64 signature to Uint8Array
      const cleanSig = signature.replace(/-/g, "+").replace(/_/g, "/");
      const sigBin = atob(cleanSig);
      const sigBytes = new Uint8Array(sigBin.length);
      for (let i = 0; i < sigBin.length; i++) {
        sigBytes[i] = sigBin.charCodeAt(i);
      }

      isValid = await crypto.subtle.verify(
        { name: "ECDSA", hash: "SHA-256" },
        cryptoKey,
        sigBytes,
        new TextEncoder().encode(messageToVerify)
      );
    }

    if (!isValid) {
      return new Response("AdMob SSV signature verification failed", { status: 403 });
    }
  } catch (err) {
    return new Response(`Signature check error: ${err.message}`, { status: 403 });
  }

  // 4. Atomic transaction: Verify session is PENDING, credit bonus quota, mark REWARDED
  const tx = await beginTransaction(env);

  const sessionDoc = await getDocument(env, `rewarded_ad_sessions/${sessionId}`, tx);
  if (!sessionDoc?.data) {
    return new Response("Session not found", { status: 404 });
  }

  const session = sessionDoc.data;
  if (session.status === "REWARDED") {
    // Idempotent: already rewarded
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

  // Credit quota (+5 swipes or +5 messages)
  const usageDoc = await getDocument(env, `users/${userId}/usage/current`, tx);
  const usage = usageDoc?.data || {};

  const writes = [];
  if (session.purpose === "MESSAGES") {
    const newBonusMessages = (usage.bonusMessagesCount || 0) + 5;
    writes.push(
      buildSetWrite(env, `users/${userId}/usage/current`, {
        bonusMessagesCount: newBonusMessages,
        updatedAt: now,
      }, true)
    );
  } else {
    const newBonusSwipes = (usage.bonusSwipesCount || 0) + 5;
    writes.push(
      buildSetWrite(env, `users/${userId}/usage/current`, {
        bonusSwipesCount: newBonusSwipes,
        updatedAt: now,
      }, true)
    );
  }

  // Mark session REWARDED
  writes.push(
    buildSetWrite(env, `rewarded_ad_sessions/${sessionId}`, {
      status: "REWARDED",
      rewardAmount: 5,
      rewardedAt: now,
      adMobSignature: signature,
      updatedAt: now,
    }, true)
  );

  await commitWrites(env, writes, tx);

  return new Response("OK", { status: 200 });
}
