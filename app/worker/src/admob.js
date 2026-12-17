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

const VALID_PURPOSES = [
  "SWIPES",
  "MESSAGES",
  "BOOST",
  "DISCOVER_PROFILES",
  "WHO_LIKED_ME",
  "REWIND",
  "PASSPORT",
  "ADVANCED_FILTERS",
  "CALL_DURATION",
];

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
 * Converts ASN.1 DER signature to 64-byte raw IEEE P1363 format (32-byte r + 32-byte s).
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
 * 1. Create a new Rewarded Ad Session before showing an ad.
 */
export async function handleCreateRewardedAdSession(env, authUser, body) {
  const callerUid = authUser.uid;
  const purpose = typeof body?.purpose === "string" ? body.purpose.trim().toUpperCase() : "SWIPES";

  if (!VALID_PURPOSES.includes(purpose)) {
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

  const usageDoc = await getDocument(env, `users/${callerUid}/usage/current`);
  const usage = usageDoc?.data || {};

  return {
    success: true,
    sessionId,
    status: sessionDoc.data.status,
    purpose: sessionDoc.data.purpose,
    userId: sessionDoc.data.userId,
    rewardAmount: sessionDoc.data.rewardAmount || 5,
    bonusSwipesCount: usage.bonusSwipesCount || 0,
    bonusMessagesCount: usage.bonusMessagesCount || 0,
    boostEndTime: usage.boostEndTime || 0,
    extraProfilesUnlocked: usage.extraProfilesUnlocked || 0,
    whoLikedMeUnlockedUntil: usage.whoLikedMeUnlockedUntil || 0,
    passportUnlockedUntil: usage.passportUnlockedUntil || 0,
    advancedFiltersUnlockedUntil: usage.advancedFiltersUnlockedUntil || 0,
    bonusCallMinutes: usage.bonusCallMinutes || 0,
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
  const customData = params.get("custom_data") || params.get("custom_data_param") || "";
  let userIdParam = (params.get("user_id") || "").trim();

  if (!signature || !keyId || (!customData && !userIdParam)) {
    return new Response("Missing required AdMob SSV parameters", { status: 400 });
  }

  let sessionId = "";
  let userId = userIdParam;

  if (customData.includes(":")) {
    const sepIdx = customData.indexOf(":");
    sessionId = customData.slice(0, sepIdx).trim();
    if (!userId) {
      userId = customData.slice(sepIdx + 1).trim();
    }
  } else {
    sessionId = customData.trim();
  }

  if (!sessionId) {
    return new Response("Missing sessionId in custom_data", { status: 400 });
  }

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
      let cryptoKey;
      if (matchingKey.x && matchingKey.y) {
        // JWK format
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
        // SPKI format (base64 or pem)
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

      // Convert URL-safe base64 signature to Uint8Array
      const cleanSig = signature.replace(/-/g, "+").replace(/_/g, "/");
      const sigBin = atob(cleanSig);
      let sigBytes = new Uint8Array(sigBin.length);
      for (let i = 0; i < sigBin.length; i++) {
        sigBytes[i] = sigBin.charCodeAt(i);
      }
      sigBytes = derToP1363(sigBytes);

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
  if (session.status === "REWARDED" || session.status === "GRANTED") {
    // Idempotent: already rewarded
    return new Response("OK (already rewarded)", { status: 200 });
  }

  if (session.status !== "PENDING") {
    return new Response(`Session status is '${session.status}', cannot reward`, { status: 409 });
  }

  if (!userId) {
    userId = session.userId;
  } else if (session.userId !== userId) {
    return new Response("Session user mismatch", { status: 403 });
  }

  const now = Date.now();
  if (session.expiresAt && session.expiresAt < now) {
    return new Response("Session has expired", { status: 410 });
  }

  // Credit quota based on verified purpose
  const usageDoc = await getDocument(env, `users/${userId}/usage/current`, tx);
  const usage = usageDoc?.data || {};

  const writes = [];
  const updatedUsage = { updatedAt: now };
  let rewardAmount = 5;

  switch (session.purpose) {
    case "MESSAGES": {
      rewardAmount = 5;
      updatedUsage.bonusMessagesCount = (usage.bonusMessagesCount || 0) + 5;
      break;
    }
    case "SWIPES": {
      rewardAmount = 5;
      updatedUsage.bonusSwipesCount = (usage.bonusSwipesCount || 0) + 5;
      break;
    }
    case "DISCOVER_PROFILES": {
      rewardAmount = 10;
      updatedUsage.extraProfilesUnlocked = (usage.extraProfilesUnlocked || 0) + 10;
      break;
    }
    case "BOOST": {
      rewardAmount = 30; // 30 min boost
      updatedUsage.boostEndTime = Math.max(usage.boostEndTime || 0, now) + 30 * 60 * 1000;
      break;
    }
    case "WHO_LIKED_ME": {
      rewardAmount = 24; // 24 hours
      updatedUsage.whoLikedMeUnlockedUntil = Math.max(usage.whoLikedMeUnlockedUntil || 0, now) + 24 * 60 * 60 * 1000;
      break;
    }
    case "REWIND": {
      rewardAmount = 1;
      updatedUsage.bonusRewinds = (usage.bonusRewinds || 0) + 1;
      break;
    }
    case "PASSPORT": {
      rewardAmount = 24; // 24 hours
      updatedUsage.passportUnlockedUntil = Math.max(usage.passportUnlockedUntil || 0, now) + 24 * 60 * 60 * 1000;
      break;
    }
    case "ADVANCED_FILTERS": {
      rewardAmount = 24; // 24 hours
      updatedUsage.advancedFiltersUnlockedUntil = Math.max(usage.advancedFiltersUnlockedUntil || 0, now) + 24 * 60 * 60 * 1000;
      break;
    }
    case "CALL_DURATION": {
      rewardAmount = 15; // 15 mins
      updatedUsage.bonusCallMinutes = (usage.bonusCallMinutes || 0) + 15;
      break;
    }
    default: {
      rewardAmount = 5;
      updatedUsage.bonusSwipesCount = (usage.bonusSwipesCount || 0) + 5;
      break;
    }
  }

  writes.push(
    buildSetWrite(env, `users/${userId}/usage/current`, updatedUsage, true)
  );

  // Mark session REWARDED
  writes.push(
    buildSetWrite(env, `rewarded_ad_sessions/${sessionId}`, {
      status: "REWARDED",
      rewardAmount,
      rewardedAt: now,
      adMobSignature: signature,
      updatedAt: now,
    }, true)
  );

  await commitWrites(env, writes, tx);

  return new Response("OK", { status: 200 });
}
