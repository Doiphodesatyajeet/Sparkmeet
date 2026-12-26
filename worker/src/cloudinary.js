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

  // 1. Check user profile existence and account ban/suspension status
  const callerUid = typeof authUser?.uid === "string" ? authUser.uid.trim() : "";
  if (!callerUid || callerUid.includes("..") || callerUid.includes("/")) {
    throw new Error("Invalid authenticated user ID.");
  }

  const userDocPath = `users/${callerUid}`;
  const userDoc = await getDocument(env, userDocPath);
  if (!userDoc || !userDoc.data) {
    throw new Error("User profile not found.");
  }
  if (userDoc.data.isBanned === true || userDoc.data.isSuspended === true) {
    throw new Error("Account is banned or suspended. Uploads are prohibited.");
  }

  // 2. Rate limiting per user and upload type
  const endpointKey = `upload_${uploadType}`;
  const limit = uploadType === "profile" ? 10 : 30; // 10 profile uploads / min, 30 chat uploads / min
  const windowMs = 60 * 1000;
  await enforceDistributedRateLimit(env, endpointKey, callerUid, limit, windowMs);

  // 3. Derive folder and public_id server-side
  let folder = "";
  if (uploadType === "profile") {
    folder = `sparkmeet_profiles/${callerUid}`;
  } else if (uploadType === "chat") {
    const rawConversationId = body.conversationId;
    const conversationId = typeof rawConversationId === "string" ? rawConversationId.trim() : "";
    const CONVERSATION_ID_PATTERN = /^[A-Za-z0-9_.-]{3,160}$/;
    if (
      !conversationId ||
      conversationId.includes("..") ||
      !CONVERSATION_ID_PATTERN.test(conversationId)
    ) {
      throw new Error("Invalid or missing conversationId for chat uploads.");
    }

    // Verify conversation membership in Firestore (check conversation or active match doc)
    const convDocPath = `conversations/${conversationId}`;
    const matchDocPath = `matches/${conversationId}`;

    let isParticipant = false;
    const convDoc = await getDocument(env, convDocPath);
    if (convDoc && convDoc.data) {
      const participants = convDoc.data.participantIds || convDoc.data.participants || [];
      if (Array.isArray(participants) && participants.includes(callerUid)) {
        isParticipant = true;
      }
    }

    if (!isParticipant) {
      const matchDoc = await getDocument(env, matchDocPath);
      if (matchDoc && matchDoc.data) {
        const matchStatus =
          typeof matchDoc.data.status === "string" ? matchDoc.data.status.trim().toUpperCase() : "";
        const participants = matchDoc.data.participantIds || matchDoc.data.participants || [];
        if (
          matchStatus === "ACTIVE" &&
          Array.isArray(participants) &&
          participants.includes(callerUid)
        ) {
          isParticipant = true;
        }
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

  const apiSecret =
    typeof env?.CLOUDINARY_API_SECRET === "string" ? env.CLOUDINARY_API_SECRET.trim() : "";
  const apiKey =
    typeof env?.CLOUDINARY_API_KEY === "string" ? env.CLOUDINARY_API_KEY.trim() : "";
  const cloudName =
    typeof env?.CLOUDINARY_CLOUD_NAME === "string" ? env.CLOUDINARY_CLOUD_NAME.trim() : "";

  const missingConfig = [];
  if (!apiSecret) missingConfig.push("CLOUDINARY_API_SECRET");
  if (!apiKey) missingConfig.push("CLOUDINARY_API_KEY");
  if (!cloudName) missingConfig.push("CLOUDINARY_CLOUD_NAME");

  if (missingConfig.length > 0) {
    const configErr = new Error(
      `Server configuration error: Missing required Cloudinary configuration (${missingConfig.join(", ")}).`
    );
    configErr.statusCode = 500;
    throw configErr;
  }

  const signature = await computeHmacSha1(apiSecret, paramsToSign);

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
