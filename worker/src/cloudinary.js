/**
 * Cloudinary HMAC-SHA1 secure signature generation and authorization for Cloudflare Workers.
 */

import { getDocument } from "./firestore.js";
import { enforceDistributedRateLimit } from "./rateLimiter.js";

let customCloudinarySignerForTesting = null;

export function _setCloudinarySignerForTesting(signer) {
  customCloudinarySignerForTesting = signer;
}

/**
 * Encodes string to ArrayBuffer for Web Crypto.
 */
function encodeUtf8(str) {
  return new TextEncoder().encode(str);
}

/**
 * Converts ArrayBuffer to lowercase hex string.
 */
function bufferToHex(buffer) {
  return Array.from(new Uint8Array(buffer))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

/**
 * Generates Cloudinary HMAC-SHA1 signature using Web Crypto API.
 */
async function computeHmacSha1(secret, message) {
  const keyData = encodeUtf8(secret);
  const msgData = encodeUtf8(message);

  const key = await crypto.subtle.importKey(
    "raw",
    keyData,
    { name: "HMAC", hash: "SHA-1" },
    false,
    ["sign"]
  );

  const sigBuffer = await crypto.subtle.sign("HMAC", key, msgData);
  return bufferToHex(sigBuffer);
}

/**
 * Handles generation of secure signed parameters for Cloudinary uploads.
 */
export async function handleGenerateCloudinarySignature(env, request, authUser, bodyParam) {
  if (customCloudinarySignerForTesting) {
    return await customCloudinarySignerForTesting(env, request, authUser, bodyParam);
  }

  let body = bodyParam;
  if (!body || typeof body !== "object" || Object.keys(body).length === 0) {
    try {
      body = await request.json();
    } catch (_e) {
      body = {};
    }
  }

  const uploadType = (body.uploadType || "").trim().toLowerCase();
  if (uploadType !== "profile" && uploadType !== "chat") {
    throw new Error("Invalid or missing uploadType. Expected 'profile' or 'chat'.");
  }

  // 1. Check account ban status
  const userDocPath = `users/${authUser.uid}`;
  const userDoc = await getDocument(env, userDocPath);
  if (userDoc && userDoc.data) {
    if (userDoc.data.isBanned === true || userDoc.data.isSuspended === true) {
      throw new Error("Account is banned or suspended. Uploads are prohibited.");
    }
  }

  // 2. Rate limiting per user and upload type
  const endpointKey = `upload_${uploadType}`;
  const limit = uploadType === "profile" ? 10 : 30; // 10 profile uploads / min, 30 chat uploads / min
  const windowMs = 60 * 1000;
  await enforceDistributedRateLimit(env, endpointKey, authUser.uid, limit, windowMs);

  // 3. Derive folder and public_id server-side
  let folder = "";
  if (uploadType === "profile") {
    folder = `sparkmeet_profiles/${authUser.uid}`;
  } else if (uploadType === "chat") {
    const conversationId = (body.conversationId || "").trim();
    if (!conversationId) {
      throw new Error("conversationId is required for chat uploads.");
    }

    // Verify conversation membership in Firestore (check conversation or match doc)
    const convDocPath = `conversations/${conversationId}`;
    const matchDocPath = `matches/${conversationId}`;
    
    let isParticipant = false;
    const convDoc = await getDocument(env, convDocPath);
    if (convDoc && convDoc.data) {
      const participants = convDoc.data.participantIds || convDoc.data.participants || [];
      if (Array.isArray(participants) && participants.includes(authUser.uid)) {
        isParticipant = true;
      }
    }

    if (!isParticipant) {
      const matchDoc = await getDocument(env, matchDocPath);
      if (matchDoc && matchDoc.data) {
        const participants = matchDoc.data.participantIds || matchDoc.data.participants || [];
        if (Array.isArray(participants) && participants.includes(authUser.uid)) {
          isParticipant = true;
        }
      }
    }

    if (!isParticipant) {
      // Allow if conversationId contains authUser.uid (e.g. sender_receiver convention)
      if (conversationId.includes(authUser.uid)) {
        isParticipant = true;
      }
    }

    if (!isParticipant) {
      throw new Error("Unauthorized: You are not a participant in this conversation.");
    }

    folder = `sparkmeet_chats/${conversationId}`;
  }

  const timestamp = Math.floor(Date.now() / 1000).toString();
  const randomHex = Math.random().toString(36).substring(2, 10);
  const publicId = `sparkmeet_${authUser.uid}_${timestamp}_${randomHex}`;
  const overwrite = "false";

  // 4. Sort parameters alphabetically for Cloudinary signature:
  // folder, overwrite, public_id, timestamp
  const paramsToSign = `folder=${folder}&overwrite=${overwrite}&public_id=${publicId}&timestamp=${timestamp}`;

  const apiSecret = env.CLOUDINARY_API_SECRET;
  if (!apiSecret || typeof apiSecret !== "string" || !apiSecret.trim()) {
    throw new Error("Server configuration error: Cloudinary API secret is not configured.");
  }

  const signature = await computeHmacSha1(apiSecret, paramsToSign);
  const apiKey = env.CLOUDINARY_API_KEY || "837492817465912"; // Fallback public mock key if needed
  const cloudName = env.CLOUDINARY_CLOUD_NAME || "onhc4lut";

  return {
    success: true,
    signature,
    timestamp,
    apiKey,
    cloudName,
    publicId,
    folder,
    overwrite: false,
  };
}
