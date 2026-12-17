const functions = require("firebase-functions");
const admin = require("firebase-admin");
const crypto = require("node:crypto");
const https = require("node:https");
const { GoogleAuth } = require("google-auth-library");

let defineSecretFn = null;
try {
  const paramsMod = require("firebase-functions/params");
  if (paramsMod && typeof paramsMod.defineSecret === "function") {
    defineSecretFn = paramsMod.defineSecret;
  }
} catch (_) {
  defineSecretFn = null;
}

/**
 * Production runtime service account for Google Play Android Publisher verification (ADC).
 */
const PLAY_BILLING_RUNTIME_SERVICE_ACCOUNT =
  "sparkmeet-play-billing@zivox-430e7.iam.gserviceaccount.com";


const ADMOB_SSV_KEY_SERVER_SECRET = defineSecretFn
  ? defineSecretFn("ADMOB_SSV_KEY_SERVER_URL")
  : {
      name: "ADMOB_SSV_KEY_SERVER_URL",
      value: () => process.env.ADMOB_SSV_KEY_SERVER_URL || "",
    };

if (admin.apps.length === 0) {
  admin.initializeApp();
}

const EXPECTED_PACKAGE_NAME = "com.aistudio.sparkmeet.app";

/**
 * Helper to collect all valid, non-empty FCM tokens from user data.
 * Reads primary fcmToken and fcmTokens array/map, and deduplicates.
 */
function extractUserTokens(userData) {
  if (!userData) return [];
  const tokens = [];

  // 1. Primary fcmToken string
  if (typeof userData.fcmToken === "string" && userData.fcmToken.trim().length > 0) {
    tokens.push(userData.fcmToken.trim());
  }

  // 2. Known devices fcmTokens array / map
  if (Array.isArray(userData.fcmTokens)) {
    for (const t of userData.fcmTokens) {
      if (typeof t === "string" && t.trim().length > 0) {
        tokens.push(t.trim());
      }
    }
  } else if (userData.fcmTokens && typeof userData.fcmTokens === "object") {
    for (const key of Object.keys(userData.fcmTokens)) {
      const val = userData.fcmTokens[key];
      if (typeof val === "string" && val.trim().length > 0) {
        tokens.push(val.trim());
      } else if (val === true && key.trim().length > 0) {
        tokens.push(key.trim());
      }
    }
  }

  // 3. Fallback compatibility tokens
  if (Array.isArray(userData.tokens)) {
    for (const t of userData.tokens) {
      if (typeof t === "string" && t.trim().length > 0) {
        tokens.push(t.trim());
      }
    }
  }

  if (typeof userData.pushToken === "string" && userData.pushToken.trim().length > 0) {
    tokens.push(userData.pushToken.trim());
  }

  if (typeof userData.deviceToken === "string" && userData.deviceToken.trim().length > 0) {
    tokens.push(userData.deviceToken.trim());
  }

  // Deduplicate tokens
  return [...new Set(tokens)];
}

/**
 * Checks if an FCM error code indicates a permanently invalid/unregistered token.
 */
function isPermanentlyInvalidTokenError(errorCode, errorMessage = "") {
  const code = (errorCode || "").toLowerCase();
  const msg = (errorMessage || "").toLowerCase();
  return (
    code === "messaging/registration-token-not-registered" ||
    code === "messaging/invalid-registration-token" ||
    code === "messaging/invalid-argument" ||
    msg.includes("not registered") ||
    msg.includes("invalid registration token") ||
    msg.includes("requested entity was not found")
  );
}

/**
 * Helper to fetch FCM tokens from users/{userId}/private/details and fallback to public users/{userId}.
 */
async function getUserTokensFromFirestore(userId, publicUserData) {
  let privateData = {};
  try {
    const privateRef = admin.firestore().collection("users").doc(userId).collection("private");
    if (privateRef && typeof privateRef.doc === "function") {
      const privateSnap = await privateRef.doc("details").get();
      if (privateSnap && privateSnap.exists) {
        privateData = privateSnap.data() || {};
      }
    }
  } catch (err) {
    // Fallback gracefully if private subcollection is unavailable in mocked unit environments
  }
  const combinedTokens = [
    ...extractUserTokens(privateData),
    ...extractUserTokens(publicUserData),
  ];
  return {
    tokens: [...new Set(combinedTokens)],
    primaryToken: privateData.fcmToken || (publicUserData && publicUserData.fcmToken) || null,
  };
}

/**
 * Helper to remove only invalid/unregistered tokens from a user's private/details and public document.
 */
async function removeInvalidTokens(userId, invalidTokens, currentPrimaryToken) {
  if (!userId || !invalidTokens || invalidTokens.length === 0) return;
  try {
    console.log(`[INVALID_TOKEN] Removing ${invalidTokens.length} invalid token(s) for user ${userId}`);
    const updates = {
      fcmTokens: admin.firestore.FieldValue.arrayRemove(...invalidTokens),
      fcmTokenInvalidAt: admin.firestore.FieldValue.serverTimestamp(),
    };
    if (currentPrimaryToken && invalidTokens.includes(currentPrimaryToken)) {
      updates.fcmToken = admin.firestore.FieldValue.delete();
    }
    const userDocRef = admin.firestore().collection("users").doc(userId);
    try {
      if (typeof userDocRef.collection === "function") {
        await userDocRef.collection("private").doc("details").set(updates, { merge: true });
      }
    } catch (privErr) {
      // Ignore if private/details does not exist
    }
    await userDocRef.update(updates);
  } catch (err) {
    console.error(`[INVALID_TOKEN] Failed to remove invalid tokens for user ${userId}:`, err.message);
  }
}

/**
 * Checks whether a user document represents an approved, active user.
 * NEVER trusts client-modifiable or profile-level fields like userData.isAdmin or userData.role
 * as an authorization or approval bypass.
 */
function isUserApproved(userData) {
  if (!userData || typeof userData !== "object") return false;
  if (userData.isBanned === true || userData.isSuspended === true) return false;
  const status = String(userData.verificationStatus || "").toLowerCase().trim();
  return status === "approved";
}

/**
 * Checks whether a user document represents an active (non-banned, non-suspended) member
 * for community chat push delivery where selfie verification is not gated.
 */
function isUserAccountActive(userData) {
  if (!userData || typeof userData !== "object") return false;
  if (userData.isBanned === true || userData.isSuspended === true) return false;
  return true;
}

// Keep alias for compatibility while strictly enforcing no profile-field admin trust
const isUserApprovedOrAdmin = isUserApproved;

/**
 * Leap year helper for Gregorian calendar dates.
 */
function isLeapYear(year) {
  return Number.isInteger(year) && ((year % 4 === 0 && year % 100 !== 0) || year % 400 === 0);
}

/**
 * Validates exact calendar date (year, month 1..12, day 1..daysInMonth).
 * Rejects impossible dates like 2000-02-31, 2001-02-29, 1999-04-31.
 */
function isValidCalendarDate(year, month, day) {
  if (!Number.isInteger(year) || !Number.isInteger(month) || !Number.isInteger(day)) {
    return false;
  }
  if (year < 1900 || year > 2100) return false;
  if (month < 1 || month > 12) return false;
  const daysInMonths = [
    31,
    isLeapYear(year) ? 29 : 28,
    31,
    30,
    31,
    30,
    31,
    31,
    30,
    31,
    30,
    31,
  ];
  const maxDay = daysInMonths[month - 1];
  return day >= 1 && day <= maxDay;
}

/**
 * Trusted backend age calculation from private DOB (ISO YYYY-MM-DD or epoch ms).
 * Enforces exact calendar date validation (leap years and month lengths).
 * Never trusts client-supplied age values.
 */
function calculateAgeFromDob(dobValue, nowDate = new Date()) {
  if (dobValue === null || dobValue === undefined || dobValue === "") {
    return { valid: false, age: 0, isAdult: false };
  }

  let year;
  let month;
  let day;

  if (typeof dobValue === "number" && Number.isFinite(dobValue)) {
    const d = new Date(dobValue);
    if (Number.isNaN(d.getTime())) return { valid: false, age: 0, isAdult: false };
    year = d.getUTCFullYear();
    month = d.getUTCMonth() + 1;
    day = d.getUTCDate();
    if (!isValidCalendarDate(year, month, day)) {
      return { valid: false, age: 0, isAdult: false };
    }
  } else if (typeof dobValue === "string") {
    const trimmed = dobValue.trim();
    const match = /^(\d{4})-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])$/.exec(trimmed);
    if (!match) {
      return { valid: false, age: 0, isAdult: false };
    }
    year = Number.parseInt(match[1], 10);
    month = Number.parseInt(match[2], 10);
    day = Number.parseInt(match[3], 10);
    if (!isValidCalendarDate(year, month, day)) {
      return { valid: false, age: 0, isAdult: false };
    }
  } else {
    return { valid: false, age: 0, isAdult: false };
  }

  const curYear = nowDate.getUTCFullYear();
  const curMonth = nowDate.getUTCMonth() + 1;
  const curDay = nowDate.getUTCDate();

  let age = curYear - year;
  if (curMonth < month || (curMonth === month && curDay < day)) {
    age -= 1;
  }

  const valid = age >= 0 && age <= 120;
  return {
    valid,
    age,
    isAdult: valid && age >= 18,
  };
}

/**
 * Bidirectional block and hiddenUsers check in Firestore across:
 * - /blocks/{uid1}_{uid2}
 * - /blocks/{uid2}_{uid1}
 * - /users/{uid1}/hiddenUsers/{uid2}
 * - /users/{uid2}/hiddenUsers/{uid1}
 * Fails closed (returns true) if uid1/uid2 are invalid or if Firestore lookup fails.
 */
async function isPairBlockedInFirestore(uid1, uid2) {
  if (!uid1 || !uid2) return true;
  try {
    const db = admin.firestore();
    const [b1, b2, h1, h2] = await Promise.all([
      db.collection("blocks").doc(`${uid1}_${uid2}`).get(),
      db.collection("blocks").doc(`${uid2}_${uid1}`).get(),
      db.collection("users").doc(uid1).collection("hiddenUsers").doc(uid2).get(),
      db.collection("users").doc(uid2).collection("hiddenUsers").doc(uid1).get(),
    ]);
    return Boolean(
      (b1 && b1.exists) ||
      (b2 && b2.exists) ||
      (h1 && h1.exists) ||
      (h2 && h2.exists)
    );
  } catch (err) {
    console.error(`[SECURITY] Block/hiddenUsers check failed for ${uid1} <-> ${uid2}, failing closed:`, err.message);
    return true;
  }
}

/**
 * Trusted backend notification rate limiter using server-only system_locks collection.
 * Prevents notification spam across LIKE, SUPER_LIKE, MATCH, CHAT, and CALL notifications.
 * FAIL-CLOSED: Any transaction or Firestore error returns { allowed: false }.
 */
async function checkNotificationRateLimit(senderId, receiverId, notifType, nowMs = Date.now()) {
  if (!senderId || !receiverId || !notifType) {
    return { allowed: false, reason: "invalid_params", cooldownMs: 0 };
  }
  const typeUpper = String(notifType).toUpperCase();
  const cooldownMs =
    typeUpper === "LIKE" || typeUpper === "SUPER_LIKE" || typeUpper === "MATCH"
      ? 60000
      : 3000;
  const lockId = `notif_rate_${senderId}_${receiverId}_${typeUpper}`;
  const lockRef = admin.firestore().collection("system_locks").doc(lockId);

  try {
    let allowed = false;
    await admin.firestore().runTransaction(async (tx) => {
      const snap = await tx.get(lockRef);
      if (snap && snap.exists) {
        const lastSentAt = Number(snap.data()?.lastSentAt || 0);
        if (nowMs - lastSentAt < cooldownMs) {
          allowed = false;
          return;
        }
      }
      tx.set(
        lockRef,
        {
          senderId,
          receiverId,
          type: typeUpper,
          lastSentAt: nowMs,
        },
        { merge: true }
      );
      allowed = true;
    });
    return { allowed, cooldownMs };
  } catch (err) {
    console.error(`[RATE_LIMIT] Transaction failed for ${lockId}, failing closed:`, err.message);
    return { allowed: false, reason: "transaction_error", error: err.message, cooldownMs };
  }
}

/**
 * Cloud Function triggered whenever a new chat message is created in Firestore:
 * Path: conversations/{conversationId}/messages/{messageId}
 */
exports.sendChatMessageNotification = functions.firestore
  .document("conversations/{conversationId}/messages/{messageId}")
  .onCreate(async (snap, context) => {
    try {
      const messageData = snap.data();
      const conversationId = context.params.conversationId;
      const messageId = context.params.messageId;

      if (!messageData) {
        console.log(`[FCM] Message data is empty for msgId=${messageId}`);
        return null;
      }

      let senderId = messageData.senderId || messageData.fromUid || "";
      let receiverId = messageData.receiverId || messageData.toUid || "";
      const messageType = (messageData.type || "TEXT").toUpperCase();
      const rawText = messageData.messageText || messageData.text || "";

      // If receiverId is not directly in message, extract from conversation document participants
      if (!receiverId && conversationId) {
        try {
          const convDoc = await admin.firestore().collection("conversations").doc(conversationId).get();
          if (convDoc.exists) {
            const convData = convDoc.data() || {};
            const participants = convData.participantIds || convData.participants || [convData.user1Id, convData.user2Id].filter(Boolean);
            receiverId = participants.find((id) => id !== senderId) || "";
          }
        } catch (convErr) {
          console.warn(`[FCM] Could not fetch conversation participants for ${conversationId}:`, convErr.message);
        }
      }

      // Logging: Message Created
      console.log(`[MESSAGE_CREATED] convId=${conversationId}, msgId=${messageId}, senderId=${senderId}, receiverId=${receiverId}, type=${messageType}`);

      // Validation: Suppress invalid or self-sent notifications
      if (!senderId || !receiverId || senderId === receiverId) {
        console.log(`[FCM] Aborted: Missing or matching senderId (${senderId}) / receiverId (${receiverId})`);
        return null;
      }

      // Fetch sender profile
      let senderName = "Matang Connect Member";
      const senderDoc = await admin.firestore().collection("users").doc(senderId).get();
      if (!senderDoc.exists) {
        console.log(`[FCM] Sender user document not found for ${senderId}`);
        return null;
      }
      const senderData = senderDoc.data() || {};
      senderName = senderData.displayName || senderData.name || senderData.firstName || senderData.username || "Matang Connect Member";

      // Moderation Check: Both participants must be active (not banned or suspended)
      if (!isUserAccountActive(senderData)) {
        console.log(`[FCM] Suppressed chat notification: sender ${senderId} is banned or suspended`);
        return null;
      }

      // Bidirectional check across /blocks and /users/{uid}/hiddenUsers
      if (await isPairBlockedInFirestore(senderId, receiverId)) {
        console.log(`[FCM] Suppressed chat notification: block or hiddenUsers entry exists between ${senderId} and ${receiverId}`);
        return null;
      }

      const rateLimit = await checkNotificationRateLimit(senderId, receiverId, "CHAT");
      if (!rateLimit.allowed) {
        console.log(`[FCM] Rate-limited chat notification from ${senderId} to ${receiverId}`);
        return null;
      }

      const receiverDoc = await admin.firestore().collection("users").doc(receiverId).get();
      if (!receiverDoc.exists) {
        console.log(`[FCM] Recipient user document not found for ${receiverId}`);
        return null;
      }

      const receiverData = receiverDoc.data() || {};
      if (!isUserAccountActive(receiverData)) {
        console.log(`[FCM] Suppressed chat notification: receiver ${receiverId} is banned or suspended`);
        return null;
      }

      const { tokens, primaryToken } = await getUserTokensFromFirestore(receiverId, receiverData);
      if (tokens.length === 0) {
        console.log(`[TOKEN_NOT_FOUND] Receiver ${receiverId} does not have any active registered FCM tokens`);
        return null;
      }

      console.log(`[TOKEN_FOUND] Receiver ${receiverId} has ${tokens.length} registered token(s)`);

      // Format notification title & preview body
      const title = `New message from ${senderName} 💬`;
      let body = rawText;

      switch (messageType) {
        case "IMAGE":
        case "PHOTO":
          body = "📷 Sent you a photo";
          break;
        case "FILE":
        case "DOCUMENT":
          body = "📎 Sent you a file";
          break;
        case "VOICE":
        case "AUDIO":
          body = "🎙️ Sent you a voice message";
          break;
        case "CALL":
        case "VIDEO_CALL":
        case "VOICE_CALL":
          body = "📞 Incoming call";
          break;
        default:
          if (!body || body.trim().length === 0) {
            body = "Sent you a message";
          }
          break;
      }

      if (body.length > 150) {
        body = body.substring(0, 147) + "...";
      }

      // Build Multicast / High-Priority FCM Payload
      const messagePayload = {
        tokens: tokens,
        notification: {
          title: title,
          body: body,
        },
        data: {
          type: "CHAT",
          senderId: String(senderId),
          senderName: String(senderName),
          receiverId: String(receiverId),
          conversationId: String(conversationId),
          messageId: String(messageId),
          messageType: String(messageType),
          text: String(body),
          messageText: String(body),
          extra_target_screen: "chat",
          extra_target_uid: String(senderId),
          click_action: "OPEN_CHAT_ACTIVITY",
        },
        android: {
          priority: "high",
          notification: {
            channelId: "spark_chat_channel",
            sound: "default",
            priority: "high",
            defaultSound: true,
            defaultVibrateTimings: true,
            clickAction: "OPEN_CHAT_ACTIVITY",
            visibility: "private",
            tag: `chat_${conversationId}`,
          },
        },
      };

      console.log(`[NOTIFICATION_REQUEST] recipient UID=${receiverId}, token count=${tokens.length}, notification title="${title}", notification type=${messageType}`);

      const response = await admin.messaging().sendEachForMulticast(messagePayload);

      // Handle failed & invalid / expired tokens
      const failedErrorCodes = [];
      const invalidTokens = [];
      response.responses.forEach((resp, idx) => {
        if (!resp.success && resp.error) {
          const errCode = resp.error.code || "unknown";
          const errMsg = resp.error.message || "";
          failedErrorCodes.push(errCode);
          console.warn(`[FCM_SEND_FAILED] recipient UID=${receiverId}, token index=${idx}, error code=${errCode}, message=${errMsg}`);
          if (isPermanentlyInvalidTokenError(errCode, errMsg)) {
            invalidTokens.push(tokens[idx]);
          }
        }
      });

      console.log(`[FCM_RESPONSE] recipient UID=${receiverId}, token count=${tokens.length}, notification title="${title}", notification type=${messageType}, successCount=${response.successCount}, failureCount=${response.failureCount}, failed token error codes=[${failedErrorCodes.join(", ")}]`);

      if (invalidTokens.length > 0) {
        await removeInvalidTokens(receiverId, invalidTokens, primaryToken);
      }

      return { success: response.successCount > 0, successCount: response.successCount, failureCount: response.failureCount };
    } catch (error) {
      console.error("[FCM_SEND_FAILED] Unexpected error in sendChatMessageNotification:", error);
      return { success: false, error: error.message };
    }
  });

/**
 * Cloud Function triggered whenever a new call session document is created:
 * Path: calls/{callId}
 */
exports.sendCallNotification = functions.firestore
  .document("calls/{callId}")
  .onCreate(async (snap, context) => {
    try {
      const callData = snap.data();
      const callId = context.params.callId;

      if (!callData) {
        console.log(`[SPARK][CALL] Call data is empty for callId=${callId}`);
        return null;
      }

      const callerId = callData.callerId || "";
      const receiverId = callData.receiverId || "";
      const rawCallType = (callData.callType || "AUDIO_CALL").toUpperCase();
      const isVideo = rawCallType.includes("VIDEO");
      const callType = isVideo ? "VIDEO_CALL" : "AUDIO_CALL";
      const status = (callData.status || "RINGING").toUpperCase();

      console.log(`[MESSAGE_CREATED] type=CALL, callId=${callId}, callerId=${callerId}, receiverId=${receiverId}, callType=${callType}, status=${status}`);

      if (!callerId || !receiverId || callerId === receiverId) {
        console.log(`[SPARK][CALL] Invalid caller/receiver IDs: caller=${callerId}, receiver=${receiverId}`);
        return null;
      }

      if (status !== "RINGING" && status !== "CALLING") {
        console.log(`[SPARK][CALL] Status ${status} is not RINGING; skipping FCM dispatch`);
        return null;
      }

      if (await isPairBlockedInFirestore(callerId, receiverId)) {
        console.log(`[SPARK][CALL] Suppressed call notification due to block/hiddenUsers between ${callerId} and ${receiverId}`);
        return null;
      }

      const rateCheck = await checkNotificationRateLimit(callerId, receiverId, "CALL");
      if (!rateCheck.allowed) {
        console.log(`[SPARK][CALL] Rate-limited call notification from ${callerId} to ${receiverId}`);
        return null;
      }

      // Fetch caller profile
      const callerDoc = await admin.firestore().collection("users").doc(callerId).get();
      if (!callerDoc.exists) {
        console.log(`[SPARK][CALL] Caller document not found: ${callerId}`);
        return null;
      }
      const cData = callerDoc.data() || {};
      let callerName = callData.callerName || cData.displayName || cData.name || cData.firstName || cData.username || "Spark User";
      let callerPhoto = callData.callerPhotoUrl || (cData.photoUrls && cData.photoUrls[0]) || cData.photoUrl || "";

      // Security Verification: Both participants must be approved users to start/receive calls
      if (!isUserApproved(cData)) {
        console.log(`[SPARK][CALL] Suppressed call notification: caller ${callerId} is not approved`);
        return null;
      }

      // Fetch receiver profile & tokens
      const receiverDoc = await admin.firestore().collection("users").doc(receiverId).get();
      if (!receiverDoc.exists) {
        console.log(`[SPARK][CALL] Receiver doc ${receiverId} not found`);
        return null;
      }

      const receiverData = receiverDoc.data() || {};
      if (!isUserApproved(receiverData)) {
        console.log(`[SPARK][CALL] Suppressed call notification: receiver ${receiverId} is not approved`);
        return null;
      }

      const { tokens, primaryToken } = await getUserTokensFromFirestore(receiverId, receiverData);
      if (tokens.length === 0) {
        console.log(`[TOKEN_NOT_FOUND] Receiver ${receiverId} does not have an active FCM token for incoming call`);
        return null;
      }

      console.log(`[TOKEN_FOUND] Receiver ${receiverId} has ${tokens.length} token(s) for incoming call`);

      const title = isVideo
        ? `Incoming video call from ${callerName} 📹`
        : `Incoming audio call from ${callerName} 📞`;
      const body = "Tap to answer incoming call";

      const callPayload = {
        tokens: tokens,
        notification: {
          title: title,
          body: body,
        },
        data: {
          type: "CALL",
          callId: String(callId),
          callerId: String(callerId),
          callerName: String(callerName),
          callerPhoto: String(callerPhoto),
          receiverId: String(receiverId),
          callType: String(callType),
          extra_target_screen: "call",
          extra_target_uid: String(callerId),
          click_action: "OPEN_CALL_ACTIVITY",
        },
        android: {
          priority: "high",
          notification: {
            channelId: "spark_calls_channel",
            sound: "default",
            priority: "high",
            defaultSound: true,
            defaultVibrateTimings: true,
            clickAction: "OPEN_CALL_ACTIVITY",
          },
        },
      };

      console.log(`[NOTIFICATION_REQUEST] recipient UID=${receiverId}, token count=${tokens.length}, notification title="${title}", notification type=CALL`);
      const response = await admin.messaging().sendEachForMulticast(callPayload);

      const failedErrorCodes = [];
      const invalidTokens = [];
      response.responses.forEach((resp, idx) => {
        if (!resp.success && resp.error) {
          const errCode = resp.error.code || "unknown";
          const errMsg = resp.error.message || "";
          failedErrorCodes.push(errCode);
          console.warn(`[FCM_SEND_FAILED] recipient UID=${receiverId}, token index=${idx}, error code=${errCode}, message=${errMsg}`);
          if (isPermanentlyInvalidTokenError(errCode, errMsg)) {
            invalidTokens.push(tokens[idx]);
          }
        }
      });

      console.log(`[FCM_RESPONSE] recipient UID=${receiverId}, token count=${tokens.length}, notification title="${title}", notification type=CALL, successCount=${response.successCount}, failureCount=${response.failureCount}, failed token error codes=[${failedErrorCodes.join(", ")}]`);

      if (invalidTokens.length > 0) {
        await removeInvalidTokens(receiverId, invalidTokens, primaryToken);
      }

      return { success: response.successCount > 0, successCount: response.successCount, failureCount: response.failureCount };
    } catch (err) {
      console.error(`[FCM_SEND_FAILED] Error in sendCallNotification:`, err);
      return { success: false, error: err.message };
    }
  });

/**
 * Cloud Function triggered whenever a document is created in the root notifications collection:
 * Path: notifications/{notifId}
 * Handles non-chat notifications like MATCH, LIKE, SUPER_LIKE, etc.
 */
exports.sendGeneralNotification = functions.firestore
  .document("notifications/{notifId}")
  .onCreate(async (snap, context) => {
    try {
      const notifData = snap.data();
      const notifId = context.params.notifId;

      if (!notifData) return null;

      const type = (notifData.type || "UPDATE").toUpperCase();
      // Chat messages are handled by sendChatMessageNotification, calls by sendCallNotification
      if (type === "CHAT" || type === "CALL") {
        return null;
      }

      const receiverId = notifData.userId || notifData.receiverId || "";
      const senderId = notifData.fromUserId || notifData.senderId || "";
      const title = notifData.title || "SparkMeet";
      const body = notifData.body || notifData.message || "You have a new update";

      if (!receiverId || receiverId === senderId) return null;

      // Validate sender approval if senderId is present
      if (senderId) {
        const senderDoc = await admin.firestore().collection("users").doc(senderId).get();
        if (!senderDoc.exists || !isUserApproved(senderDoc.data())) {
          console.log(`[FCM] Suppressed ${type} notification: sender ${senderId} is not approved`);
          return null;
        }
        if (await isPairBlockedInFirestore(senderId, receiverId)) {
          console.log(`[FCM] Suppressed ${type} notification due to block/hiddenUsers between ${senderId} and ${receiverId}`);
          return null;
        }
        // Only apply rate limit if not already pre-checked by dispatchUserNotification
        if (!notifData.serverVerified) {
          const rateCheck = await checkNotificationRateLimit(senderId, receiverId, type);
          if (!rateCheck.allowed) {
            console.log(`[FCM] Rate-limited ${type} notification from ${senderId} to ${receiverId}`);
            return null;
          }
        }
      }

      const receiverDoc = await admin.firestore().collection("users").doc(receiverId).get();
      if (!receiverDoc.exists) return null;

      const receiverData = receiverDoc.data() || {};
      if (!isUserApproved(receiverData)) {
        console.log(`[FCM] Suppressed ${type} notification: recipient ${receiverId} is not approved`);
        return null;
      }

      const { tokens, primaryToken } = await getUserTokensFromFirestore(receiverId, receiverData);
      if (tokens.length === 0) return null;

      const channelId = (type === "MATCH" || type === "LIKE" || type === "SUPER_LIKE") ? "spark_matches_channel" : "spark_updates_channel";
      const targetScreen = type === "MATCH" ? "matches" : (type === "LIKE" || type === "SUPER_LIKE" ? "likes" : "discovery");

      const payload = {
        tokens: tokens,
        notification: {
          title: title,
          body: body,
        },
        data: {
          type: String(type),
          senderId: String(senderId),
          receiverId: String(receiverId),
          notifId: String(notifId),
          extra_target_screen: targetScreen,
          extra_target_uid: String(senderId),
          click_action: "OPEN_MAIN_ACTIVITY",
        },
        android: {
          priority: "high",
          notification: {
            channelId: channelId,
            sound: "default",
            priority: "high",
            defaultSound: true,
            defaultVibrateTimings: true,
            clickAction: "OPEN_MAIN_ACTIVITY",
          },
        },
      };

      console.log(`[NOTIFICATION_REQUEST] recipient UID=${receiverId}, token count=${tokens.length}, notification title="${title}", notification type=${type}`);
      const response = await admin.messaging().sendEachForMulticast(payload);

      const failedErrorCodes = [];
      const invalidTokens = [];
      response.responses.forEach((resp, idx) => {
        if (!resp.success && resp.error) {
          const errCode = resp.error.code || "unknown";
          const errMsg = resp.error.message || "";
          failedErrorCodes.push(errCode);
          console.warn(`[FCM_SEND_FAILED] recipient UID=${receiverId}, token index=${idx}, error code=${errCode}, message=${errMsg}`);
          if (isPermanentlyInvalidTokenError(errCode, errMsg)) {
            invalidTokens.push(tokens[idx]);
          }
        }
      });

      console.log(`[FCM_RESPONSE] recipient UID=${receiverId}, token count=${tokens.length}, notification title="${title}", notification type=${type}, successCount=${response.successCount}, failureCount=${response.failureCount}, failed token error codes=[${failedErrorCodes.join(", ")}]`);

      if (invalidTokens.length > 0) {
        await removeInvalidTokens(receiverId, invalidTokens, primaryToken);
      }

      return { success: response.successCount > 0, successCount: response.successCount, failureCount: response.failureCount };
    } catch (err) {
      console.error("[FCM_SEND_FAILED] Error in sendGeneralNotification:", err);
      return { success: false, error: err.message };
    }
  });

/**
 * ============================================================================
 * TRUSTED USER CALLABLES (FOURTH + FIFTH SECURITY HARDENING PASS)
 * ============================================================================
 */

const ALLOWED_CLIENT_NOTIFICATION_TYPES = ["LIKE", "SUPER_LIKE", "MATCH", "CHAT"];

/**
 * Trusted Backend Notification Dispatcher:
 * Replaces direct client writes to /notifications and /users/{userId}/notifications.
 */
exports.dispatchUserNotification = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const senderUid = context.auth.uid;
  const { targetUid, title, body, type } = data || {};

  if (!targetUid || typeof targetUid !== "string" || targetUid.trim().length === 0) {
    throw new functions.https.HttpsError("invalid-argument", "Valid targetUid is required.");
  }
  if (targetUid === senderUid) {
    throw new functions.https.HttpsError("invalid-argument", "Cannot send notification to yourself.");
  }

  const typeUpper = String(type || "").toUpperCase().trim();
  if (!ALLOWED_CLIENT_NOTIFICATION_TYPES.includes(typeUpper)) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      `Notification type '${typeUpper}' is not permitted.`
    );
  }

  const cleanTitle = typeof title === "string" ? title.trim() : "";
  const cleanBody = typeof body === "string" ? body.trim() : "";
  if (cleanTitle.length < 1 || cleanTitle.length > 120 || cleanBody.length < 1 || cleanBody.length > 500) {
    throw new functions.https.HttpsError("invalid-argument", "Notification title/body length is invalid.");
  }

  const db = admin.firestore();
  const [senderSnap, receiverSnap] = await Promise.all([
    db.collection("users").doc(senderUid).get(),
    db.collection("users").doc(targetUid).get(),
  ]);

  if (!senderSnap.exists || !isUserApproved(senderSnap.data())) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Sender account must be approved and active to send notifications."
    );
  }

  if (!receiverSnap.exists || !isUserApproved(receiverSnap.data())) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      "Recipient account is not eligible to receive notifications."
    );
  }

  // Bidirectional block check across /blocks and /users/{uid}/hiddenUsers
  if (await isPairBlockedInFirestore(senderUid, targetUid)) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Notification suppressed due to block or hidden user setting."
    );
  }

  // Verify legitimate backing relationship exists in Firestore
  const pairId = senderUid < targetUid ? `${senderUid}_${targetUid}` : `${targetUid}_${senderUid}`;
  if (typeUpper === "LIKE" || typeUpper === "SUPER_LIKE") {
    const likeSnap = await db.collection("likes").doc(`${senderUid}_${targetUid}`).get();
    if (!likeSnap.exists) {
      throw new functions.https.HttpsError(
        "failed-precondition",
        "Cannot send LIKE notification without an existing like record."
      );
    }
  } else if (typeUpper === "MATCH") {
    const matchSnap = await db.collection("matches").doc(pairId).get();
    if (!matchSnap.exists) {
      throw new functions.https.HttpsError(
        "failed-precondition",
        "Cannot send MATCH notification without an existing match record."
      );
    }
  } else if (typeUpper === "CHAT") {
    const convSnap = await db.collection("conversations").doc(pairId).get();
    if (!convSnap.exists) {
      throw new functions.https.HttpsError(
        "failed-precondition",
        "Cannot send CHAT notification without an existing conversation."
      );
    }
  }

  // Fail-closed rate limit check
  const rateLimit = await checkNotificationRateLimit(senderUid, targetUid, typeUpper);
  if (!rateLimit.allowed) {
    throw new functions.https.HttpsError(
      "resource-exhausted",
      "Notification rate limit exceeded or unavailable."
    );
  }

  const now = Date.now();
  const notifRef = db.collection("notifications").doc();
  const notifId = notifRef.id;
  const notifPayload = {
    id: notifId,
    userId: targetUid,
    receiverId: targetUid,
    senderId: senderUid,
    fromUserId: senderUid,
    title: cleanTitle,
    body: cleanBody,
    message: cleanBody,
    type: typeUpper,
    timestamp: now,
    createdAt: admin.firestore.FieldValue.serverTimestamp(),
    isRead: false,
    serverVerified: true,
  };

  const batch = db.batch();
  batch.set(notifRef, notifPayload);
  batch.set(db.collection("users").doc(targetUid).collection("notifications").doc(notifId), notifPayload);
  await batch.commit();

  return { success: true, notifId };
});

/**
 * ============================================================================
 * USAGE QUOTA CONSTANTS & HELPERS (FIFTH SECURITY HARDENING PASS)
 * ============================================================================
 */
const MAX_FREE_DAILY_SWIPES = 20;
const MAX_FREE_DAILY_MESSAGES = 20;
const DAILY_RESET_INTERVAL_MS = 24 * 60 * 60 * 1000;
const DAILY_BONUS_SWIPES = 5;
const DAILY_BONUS_MESSAGES = 3;
const BOOST_DURATION_MS = 30 * 60 * 1000;
const BOOST_COOLDOWN_MS = 60 * 60 * 1000; // Minimum 1 hour between boosts

/**
 * Evaluates whether a user document + private details represent an active, non-expired Premium entitlement.
 * Fails closed:
 * - Requires userData to be a valid object with isPremium === true or premiumStatus === true.
 * - Requires a present, finite, positive numeric expiry timestamp (premiumExpiryDate) strictly greater than nowMs.
 * - Missing, zero, negative, NaN, boolean, non-numeric/malformed, or expired timestamps always return false.
 */
function hasActivePremiumEntitlement(userData, privData, nowMs = Date.now()) {
  if (!userData || typeof userData !== "object") return false;
  const isPrem = userData.isPremium === true || userData.premiumStatus === true;
  if (!isPrem) return false;

  const evalNow = typeof nowMs === "number" && Number.isFinite(nowMs) ? nowMs : Date.now();
  if (!Number.isFinite(evalNow) || evalNow <= 0) return false;

  const hasPrivExpiry =
    privData &&
    typeof privData === "object" &&
    privData.premiumExpiryDate !== undefined &&
    privData.premiumExpiryDate !== null;
  const rawExpiry = hasPrivExpiry ? privData.premiumExpiryDate : userData.premiumExpiryDate;

  if (
    rawExpiry === undefined ||
    rawExpiry === null ||
    typeof rawExpiry === "boolean" ||
    typeof rawExpiry === "object" ||
    (typeof rawExpiry === "string" && rawExpiry.trim() === "")
  ) {
    return false;
  }

  const expiry = Number(rawExpiry);
  if (!Number.isFinite(expiry) || expiry <= 0) {
    return false;
  }

  if (expiry <= evalNow) {
    return false;
  }

  return true;
}

/**
 * Computes and consumes 1 swipe from user's daily/bonus quota inside a Firestore transaction.
 * Throws HttpsError("resource-exhausted") if quota is exhausted.
 */
function applySwipeQuotaConsumption(userData, privData, nowMs) {
  const isPremium = hasActivePremiumEntitlement(userData, privData, nowMs);
  let dailySwipesCount = Number(userData.dailySwipesCount || 0);
  let bonusSwipesCount = Number(userData.bonusSwipesCount || 0);
  let dailyMessagesSentCount = Number(userData.dailyMessagesSentCount || 0);
  let bonusMessagesCount = Number(userData.bonusMessagesCount || 0);
  let lastDailyBonusDate = String(userData.lastDailyBonusDate || "");
  let lastDailyBonusTimestamp = Number(userData.lastDailyBonusTimestamp || 0);
  let lastResetTimestamp = Number(userData.lastResetTimestamp || 0);
  let boostEndTime = Number(userData.boostEndTime || 0);

  if (nowMs - lastResetTimestamp >= DAILY_RESET_INTERVAL_MS) {
    dailySwipesCount = 0;
    dailyMessagesSentCount = 0;
    lastResetTimestamp = nowMs;
  }

  if (!isPremium) {
    if (dailySwipesCount < MAX_FREE_DAILY_SWIPES) {
      dailySwipesCount += 1;
    } else if (bonusSwipesCount > 0) {
      bonusSwipesCount -= 1;
    } else {
      throw new functions.https.HttpsError("resource-exhausted", "Daily swipe limit reached.");
    }
  } else {
    dailySwipesCount += 1;
  }

  return {
    dailySwipesCount,
    dailyLikesCount: dailySwipesCount,
    bonusSwipesCount,
    dailyMessagesSentCount,
    dailyChatRequestsCount: dailyMessagesSentCount,
    bonusMessagesCount,
    lastDailyBonusDate,
    lastDailyBonusTimestamp,
    lastResetTimestamp,
    boostEndTime,
    updatedAt: nowMs,
  };
}

/**
 * Computes and consumes 1 message from user's daily/bonus quota inside a Firestore transaction.
 * Throws HttpsError("resource-exhausted") if quota is exhausted.
 */
function applyMessageQuotaConsumption(userData, privData, nowMs) {
  const isPremium = hasActivePremiumEntitlement(userData, privData, nowMs);
  let dailySwipesCount = Number(userData.dailySwipesCount || 0);
  let bonusSwipesCount = Number(userData.bonusSwipesCount || 0);
  let dailyMessagesSentCount = Number(userData.dailyMessagesSentCount || 0);
  let bonusMessagesCount = Number(userData.bonusMessagesCount || 0);
  let lastDailyBonusDate = String(userData.lastDailyBonusDate || "");
  let lastDailyBonusTimestamp = Number(userData.lastDailyBonusTimestamp || 0);
  let lastResetTimestamp = Number(userData.lastResetTimestamp || 0);
  let boostEndTime = Number(userData.boostEndTime || 0);

  if (nowMs - lastResetTimestamp >= DAILY_RESET_INTERVAL_MS) {
    dailySwipesCount = 0;
    dailyMessagesSentCount = 0;
    lastResetTimestamp = nowMs;
  }

  if (!isPremium) {
    if (dailyMessagesSentCount < MAX_FREE_DAILY_MESSAGES) {
      dailyMessagesSentCount += 1;
    } else if (bonusMessagesCount > 0) {
      bonusMessagesCount -= 1;
    } else {
      throw new functions.https.HttpsError("resource-exhausted", "Daily message limit reached.");
    }
  } else {
    dailyMessagesSentCount += 1;
  }

  return {
    dailySwipesCount,
    dailyLikesCount: dailySwipesCount,
    bonusSwipesCount,
    dailyMessagesSentCount,
    dailyChatRequestsCount: dailyMessagesSentCount,
    bonusMessagesCount,
    lastDailyBonusDate,
    lastDailyBonusTimestamp,
    lastResetTimestamp,
    boostEndTime,
    updatedAt: nowMs,
  };
}

/**
 * Trusted Backend Usage Counter Enforcement Callable:
 * CRITICAL 2 HARDENING:
 * - Unrestricted "GRANT_REWARDED_AD_BONUS" and "ACTIVATE_BOOST" are REMOVED from recordUserUsageAction.
 * - Rewarded ad bonuses require one-time server-issued tokens via issueRewardedAdToken + claimRewardedAdBonus.
 * - Boost activation requires activateUserBoost with server-side entitlement/token and cooldown checks.
 */
exports.recordUserUsageAction = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const action = String((data && data.action) || "").toUpperCase().trim();

  if (action === "GRANT_REWARDED_AD_BONUS") {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Unrestricted GRANT_REWARDED_AD_BONUS is disabled. Rewards are granted exclusively via verified Google AdMob SSV callbacks."
    );
  }
  if (action === "ACTIVATE_BOOST") {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Unrestricted ACTIVATE_BOOST is disabled. Use activateUserBoost (for Premium) or verified Google AdMob SSV callbacks."
    );
  }

  const allowedActions = [
    "CONSUME_SWIPE",
    "CONSUME_MESSAGE",
    "CLAIM_DAILY_BONUS",
    "RESET_DAILY_IF_NEEDED",
  ];
  if (!allowedActions.includes(action)) {
    throw new functions.https.HttpsError("invalid-argument", `Unsupported usage action '${action}'.`);
  }

  const db = admin.firestore();
  const userRef = db.collection("users").doc(uid);
  const privRef = userRef.collection("private").doc("details");
  const usageRef = userRef.collection("usage").doc("daily");
  const now = Date.now();
  const todayStr = new Date(now).toISOString().slice(0, 10);

  return await db.runTransaction(async (tx) => {
    const [userSnap, privSnap] = await Promise.all([
      tx.get(userRef),
      tx.get(privRef),
    ]);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "User profile not found.");
    }

    const u = userSnap.data() || {};
    const privData = privSnap && privSnap.exists ? privSnap.data() || {} : {};

    let usageUpdates;
    if (action === "CONSUME_SWIPE") {
      usageUpdates = applySwipeQuotaConsumption(u, privData, now);
    } else if (action === "CONSUME_MESSAGE") {
      usageUpdates = applyMessageQuotaConsumption(u, privData, now);
    } else {
      let dailySwipesCount = Number(u.dailySwipesCount || 0);
      let bonusSwipesCount = Number(u.bonusSwipesCount || 0);
      let dailyMessagesSentCount = Number(u.dailyMessagesSentCount || 0);
      let bonusMessagesCount = Number(u.bonusMessagesCount || 0);
      let lastDailyBonusDate = String(u.lastDailyBonusDate || "");
      let lastDailyBonusTimestamp = Number(u.lastDailyBonusTimestamp || 0);
      let lastResetTimestamp = Number(u.lastResetTimestamp || 0);
      let boostEndTime = Number(u.boostEndTime || 0);

      if (now - lastResetTimestamp >= DAILY_RESET_INTERVAL_MS) {
        dailySwipesCount = 0;
        dailyMessagesSentCount = 0;
        lastResetTimestamp = now;
      }

      if (action === "CLAIM_DAILY_BONUS") {
        if (lastDailyBonusDate === todayStr) {
          throw new functions.https.HttpsError("already-exists", "Daily bonus already claimed today.");
        }
        bonusSwipesCount += DAILY_BONUS_SWIPES;
        bonusMessagesCount += DAILY_BONUS_MESSAGES;
        lastDailyBonusDate = todayStr;
        lastDailyBonusTimestamp = now;
      }

      usageUpdates = {
        dailySwipesCount,
        dailyLikesCount: dailySwipesCount,
        bonusSwipesCount,
        dailyMessagesSentCount,
        dailyChatRequestsCount: dailyMessagesSentCount,
        bonusMessagesCount,
        lastDailyBonusDate,
        lastDailyBonusTimestamp,
        lastResetTimestamp,
        boostEndTime,
        updatedAt: now,
      };
    }

    tx.update(userRef, usageUpdates);
    tx.set(usageRef, { userId: uid, ...usageUpdates }, { merge: true });

    return {
      success: true,
      action,
      ...usageUpdates,
    };
  });
});

/**
 * ============================================================================
 * PRODUCTION ADMOB SERVER-SIDE VERIFICATION (SSV) & PROTECTED BOOST
 * ============================================================================
 */
const PRIMARY_REWARDED_AD_UNIT_ID = "ca-app-pub-5099694882796983/3324514369";
const FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-5099694882796983/5534983962";

/**
 * Static AdMob Console configuration per configured ad unit ID.
 * In Google AdMob Console, each Rewarded / Rewarded Interstitial ad unit has ONE static
 * `(reward_item, reward_amount)` pair configured on that ad unit (`reward_item = "reward"`, `reward_amount = 1`).
 * An individual ad unit does NOT dynamically emit different `reward_item` or `reward_amount` values per session.
 * Instead, each ad unit emits its static AdMob Console reward parameters, while `custom_data` binds the callback
 * to the server-side `rewarded_ad_sessions/{sessionId}` record whose `purpose` determines the fixed server entitlement.
 */
const ALLOWED_ADMOB_REWARDED_AD_UNITS = Object.freeze({
  [PRIMARY_REWARDED_AD_UNIT_ID]: Object.freeze({
    adUnitId: PRIMARY_REWARDED_AD_UNIT_ID,
    adFormat: "REWARDED",
    expectedRewardItem: "reward",
    expectedRewardAmount: 1,
  }),
  [FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]: Object.freeze({
    adUnitId: FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID,
    adFormat: "REWARDED_INTERSTITIAL",
    expectedRewardItem: "reward",
    expectedRewardAmount: 1,
  }),
});

/**
 * Explicit server-side mapping of each reward purpose to its allowed AdMob ad units and fixed server entitlements.
 * Client input and query parameters can NEVER alter the granted entitlement amounts (`bonusSwipes`, `bonusMessages`, or `BOOST`).
 */
const SERVER_REWARD_CATALOG = Object.freeze({
  SWIPES: Object.freeze({
    bonusSwipes: 5,
    bonusMessages: 0,
    isBoostAuthorization: false,
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  DISCOVER_PROFILES: Object.freeze({
    bonusSwipes: 10,
    bonusMessages: 0,
    isBoostAuthorization: false,
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  MESSAGES: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 5,
    isBoostAuthorization: false,
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  BOOST: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: true,
    unlockField: null,
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  WHO_LIKED_ME: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: false,
    unlockField: "whoLikedMeEndTime",
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  REWIND: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: false,
    unlockField: "rewindEndTime",
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  PASSPORT: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: false,
    unlockField: "passportEndTime",
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  ADVANCED_FILTERS: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: false,
    unlockField: "advancedFiltersEndTime",
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  CALL_DURATION: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: false,
    unlockField: "callDurationEndTime",
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
  CALL_DURATION_EXCEEDED: Object.freeze({
    bonusSwipes: 0,
    bonusMessages: 0,
    isBoostAuthorization: false,
    unlockField: "callDurationEndTime",
    allowedAdUnits: Object.freeze([PRIMARY_REWARDED_AD_UNIT_ID, FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID]),
  }),
});

/**
 * Daily Reward Quota Policy:
 * - `MAX_DAILY_REWARD_CLAIMS = 5` is the hard per-user daily cap in a UTC calendar day.
 * - `claimsCount` counts successfully `GRANTED` rewards today (`0..5`).
 * - Active, non-expired `PENDING` sessions reserve quota capacity in `reservedSessions` on
 *   `/system_locks/reward_quota_${uid}_${todayStr}` such that:
 *     `claimsCount + activePendingCount <= MAX_DAILY_REWARD_CLAIMS` (5).
 * - This prevents a user from bypassing the daily limit of 5 by pre-creating multiple `PENDING`
 *   sessions before SSV callbacks arrive, or by sending concurrent `createRewardedAdSession` requests.
 * - Expired (`expiresAt <= now`), rejected (`REJECTED`), and abandoned (`ABANDONED`) sessions
 *   atomically release their reserved slot from `reservedSessions` so unfulfilled sessions never
 *   grant >5 rewards and never permanently lock out a user whose ad failed to load/show.
 */
const MAX_DAILY_REWARD_CLAIMS = 5;
const REWARD_COOLDOWN_MS = 15 * 1000;
const REWARD_SESSION_TTL_MS = 15 * 60 * 1000; // 15 minutes session validity
const SSV_CALLBACK_DELIVERY_GRACE_MS = 5 * 60 * 1000; // 5 minutes grace period for delayed SSV callback delivery
const SSV_CLOCK_SKEW_TOLERANCE_MS = 30 * 1000; // 30 seconds clock skew tolerance
const ADMOB_VERIFIER_KEYS_URL = "https://www.gstatic.com/admob/reward/verifier-keys.json";
const ADMOB_KEYS_CACHE_TTL_MS = 6 * 60 * 60 * 1000; // 6 hours cache TTL

let cachedAdMobPublicKeys = {
  fetchedAt: 0,
  keysById: new Map(),
};

/**
 * Normalizes a Google AdMob verifier key entry ({ keyId, pem, base64 }) into a valid PEM public key.
 */
function normalizeVerifierPublicKeyPem(keyEntry) {
  if (!keyEntry || typeof keyEntry !== "object") return "";
  if (typeof keyEntry.pem === "string" && keyEntry.pem.includes("BEGIN PUBLIC KEY")) {
    return keyEntry.pem.trim();
  }
  if (typeof keyEntry.base64 === "string" && keyEntry.base64.trim().length > 0) {
    const cleanB64 = keyEntry.base64.trim().replace(/\s+/g, "");
    const lines = cleanB64.match(/.{1,64}/g) || [cleanB64];
    return `-----BEGIN PUBLIC KEY-----\n${lines.join("\n")}\n-----END PUBLIC KEY-----`;
  }
  return "";
}

/**
 * Default production fetcher for Google's official AdMob SSV verifier public keys.
 */
async function defaultAdMobPublicKeyFetcher() {
  const secretUrl =
    ADMOB_SSV_KEY_SERVER_SECRET && typeof ADMOB_SSV_KEY_SERVER_SECRET.value === "function"
      ? String(ADMOB_SSV_KEY_SERVER_SECRET.value() || "").trim()
      : "";
  const configuredUrl =
    secretUrl ||
    (process.env.ADMOB_SSV_KEY_SERVER_URL && process.env.ADMOB_SSV_KEY_SERVER_URL.trim()) ||
    ADMOB_VERIFIER_KEYS_URL;
  const res = await httpsJsonRequest(configuredUrl, {
    method: "GET",
    headers: { Accept: "application/json" },
  });
  if (res.statusCode !== 200 || !res.body || !Array.isArray(res.body.keys)) {
    throw new Error(`Failed to fetch AdMob verifier keys from ${configuredUrl} (HTTP ${res.statusCode})`);
  }
  return res.body;
}

let adMobPublicKeyFetcherImpl = defaultAdMobPublicKeyFetcher;

function _setAdMobPublicKeyFetcherForTesting(customFetcher) {
  adMobPublicKeyFetcherImpl = customFetcher || defaultAdMobPublicKeyFetcher;
  cachedAdMobPublicKeys = { fetchedAt: 0, keysById: new Map() };
}

/**
 * Resolves the PEM public key for a given AdMob `key_id`, using an in-memory TTL cache
 * and refreshing from Google's key server on cache miss or expiration.
 * Fails closed on network or parsing errors.
 */
async function getAdMobVerifierPublicKeyPem(keyId, nowMs = Date.now()) {
  const normalizedKeyId = String(keyId || "").trim();
  if (!normalizedKeyId) {
    throw new functions.https.HttpsError("invalid-argument", "Missing AdMob SSV key_id.");
  }

  const isCacheFresh =
    cachedAdMobPublicKeys.keysById.size > 0 &&
    nowMs - cachedAdMobPublicKeys.fetchedAt < ADMOB_KEYS_CACHE_TTL_MS;

  if (isCacheFresh && cachedAdMobPublicKeys.keysById.has(normalizedKeyId)) {
    return cachedAdMobPublicKeys.keysById.get(normalizedKeyId);
  }

  let payload;
  try {
    payload = await adMobPublicKeyFetcherImpl();
  } catch (err) {
    throw new functions.https.HttpsError(
      "unavailable",
      `Unable to fetch Google AdMob SSV verifier public keys: ${err.message || "network error"}. Failing closed.`
    );
  }

  if (!payload || !Array.isArray(payload.keys)) {
    throw new functions.https.HttpsError(
      "unavailable",
      "Malformed Google AdMob SSV verifier keys payload. Failing closed."
    );
  }

  const nextMap = new Map();
  for (const item of payload.keys) {
    const idStr = item && item.keyId !== undefined ? String(item.keyId).trim() : "";
    const pem = normalizeVerifierPublicKeyPem(item);
    if (idStr && pem) {
      nextMap.set(idStr, pem);
    }
  }

  cachedAdMobPublicKeys = {
    fetchedAt: nowMs,
    keysById: nextMap,
  };

  const resolvedPem = nextMap.get(normalizedKeyId);
  if (!resolvedPem) {
    throw new functions.https.HttpsError(
      "unauthenticated",
      `Unknown Google AdMob SSV key_id '${normalizedKeyId}'.`
    );
  }
  return resolvedPem;
}

/**
 * Decodes a Base64URL or standard Base64 signature string into a Buffer.
 */
function decodeBase64UrlSignature(sigString) {
  if (typeof sigString !== "string" || sigString.trim().length === 0) {
    return null;
  }
  let normalized = sigString.trim().replace(/-/g, "+").replace(/_/g, "/");
  while (normalized.length % 4 !== 0) {
    normalized += "=";
  }
  try {
    return Buffer.from(normalized, "base64");
  } catch (_) {
    return null;
  }
}

/**
 * Strictly parses Google AdMob SSV callback parameters exclusively from the raw signed query string
 * (`req.originalUrl` or `req.url`).
 * - Never reads or falls back to `req.query`, preventing `req.query` parameter overrides.
 * - Preserves `signedContentBytes` as the exact raw UTF-8 byte sequence preceding `&signature=`.
 * - Rejects malformed query strings, invalid percent-encoding, duplicate parameters anywhere in the
 *   query string, and any unsigned parameter appearing after `&signature=` other than `signature` and `key_id`.
 */
function parseAdMobSsvRequest(req) {
  const rawUrl =
    req && typeof req.originalUrl === "string" && req.originalUrl.length > 0
      ? req.originalUrl
      : req && typeof req.url === "string"
        ? req.url
        : "";

  const qIndex = rawUrl.indexOf("?");
  if (qIndex < 0) {
    return {
      validFormat: false,
      errorReason: "Missing raw query string in AdMob SSV request URL.",
      parsedQuery: {},
    };
  }

  const rawQuery = rawUrl.slice(qIndex + 1);
  if (!rawQuery || rawQuery.includes("#")) {
    return {
      validFormat: false,
      errorReason: "Empty or fragment-contaminated AdMob SSV query string.",
      parsedQuery: {},
    };
  }

  const sigMarker = "&signature=";
  const sigIdx = rawQuery.indexOf(sigMarker);
  if (sigIdx <= 0) {
    return {
      validFormat: false,
      errorReason: "Missing '&signature=' delimiter in AdMob SSV query string.",
      parsedQuery: {},
    };
  }

  // Reject multiple `&signature=` occurrences
  if (rawQuery.indexOf(sigMarker, sigIdx + 1) !== -1) {
    return {
      validFormat: false,
      errorReason: "Duplicate 'signature' parameter in AdMob SSV query string.",
      parsedQuery: {},
    };
  }

  const signedContentBytes = rawQuery.slice(0, sigIdx);
  const tailBytes = rawQuery.slice(sigIdx + 1);
  if (!signedContentBytes || !tailBytes) {
    return {
      validFormat: false,
      errorReason: "Incomplete signed content or signature tail in AdMob SSV query string.",
      parsedQuery: {},
    };
  }

  const parsedQuery = Object.create(null);
  const seenKeys = new Set();

  const decodeQueryComponentStrict = (rawPart) => {
    // Reject unescaped whitespace or control characters in raw query tokens
    if (/[\s\x00-\x1f\x7f]/.test(rawPart)) {
      throw new Error("Invalid whitespace or control character in query string.");
    }
    return decodeURIComponent(rawPart.replace(/\+/g, "%20"));
  };

  // 1. Parse all signed parameters preceding `&signature=`
  const signedTokens = signedContentBytes.split("&");
  for (const token of signedTokens) {
    if (!token) {
      return {
        validFormat: false,
        errorReason: "Malformed empty parameter token in signed query string.",
        parsedQuery: {},
      };
    }
    const eqIdx = token.indexOf("=");
    if (eqIdx <= 0) {
      return {
        validFormat: false,
        errorReason: "Malformed key=value parameter in signed query string.",
        parsedQuery: {},
      };
    }
    let key;
    let val;
    try {
      key = decodeQueryComponentStrict(token.slice(0, eqIdx));
      val = decodeQueryComponentStrict(token.slice(eqIdx + 1));
    } catch (_) {
      return {
        validFormat: false,
        errorReason: "Invalid URL percent-encoding in signed query string.",
        parsedQuery: {},
      };
    }
    if (!key) {
      return {
        validFormat: false,
        errorReason: "Empty parameter name in signed query string.",
        parsedQuery: {},
      };
    }
    if (key === "signature" || key === "key_id") {
      return {
        validFormat: false,
        errorReason: `Parameter '${key}' must not appear inside signed content bytes.`,
        parsedQuery: {},
      };
    }
    if (seenKeys.has(key)) {
      return {
        validFormat: false,
        errorReason: `Duplicate query parameter '${key}' is not allowed.`,
        parsedQuery: {},
      };
    }
    seenKeys.add(key);
    parsedQuery[key] = val;
  }

  // 2. Parse tail parameters starting at `signature=...`
  //    Strictly allow ONLY `signature` and `key_id` in the unsigned tail.
  const tailTokens = tailBytes.split("&");
  for (const token of tailTokens) {
    if (!token) {
      return {
        validFormat: false,
        errorReason: "Malformed empty parameter token in signature tail.",
        parsedQuery: {},
      };
    }
    const eqIdx = token.indexOf("=");
    if (eqIdx <= 0) {
      return {
        validFormat: false,
        errorReason: "Malformed key=value parameter in signature tail.",
        parsedQuery: {},
      };
    }
    let key;
    let val;
    try {
      key = decodeQueryComponentStrict(token.slice(0, eqIdx));
      val = decodeQueryComponentStrict(token.slice(eqIdx + 1));
    } catch (_) {
      return {
        validFormat: false,
        errorReason: "Invalid URL percent-encoding in signature tail.",
        parsedQuery: {},
      };
    }
    if (seenKeys.has(key)) {
      return {
        validFormat: false,
        errorReason: `Duplicate query parameter '${key}' is not allowed.`,
        parsedQuery: {},
      };
    }
    if (key !== "signature" && key !== "key_id") {
      return {
        validFormat: false,
        errorReason: `Unsigned tail parameter '${key}' after '&signature=' is not allowed.`,
        parsedQuery: {},
      };
    }
    seenKeys.add(key);
    parsedQuery[key] = val;
  }

  const signature = typeof parsedQuery.signature === "string" ? parsedQuery.signature.trim() : "";
  const keyId = typeof parsedQuery.key_id === "string" ? parsedQuery.key_id.trim() : "";
  if (!signature || !keyId) {
    return {
      validFormat: false,
      errorReason: "Missing non-empty 'signature' or 'key_id' in AdMob SSV query string.",
      parsedQuery: {},
    };
  }

  return {
    validFormat: true,
    signedContentBytes,
    signature,
    keyId,
    parsedQuery: Object.assign({}, parsedQuery),
  };
}

/**
 * Verifies the Google AdMob SSV ECDSA-SHA256 signature against the PEM public key.
 */
function verifyAdMobEcdsaSignature(signedContentBytes, signatureB64Url, publicKeyPem) {
  if (!signedContentBytes || !signatureB64Url || !publicKeyPem) return false;
  const sigBuf = decodeBase64UrlSignature(signatureB64Url);
  if (!sigBuf || sigBuf.length === 0) return false;
  try {
    const verifier = crypto.createVerify("SHA256");
    verifier.update(Buffer.from(signedContentBytes, "utf8"));
    verifier.end();
    return verifier.verify(publicKeyPem, sigBuf);
  } catch (_) {
    return false;
  }
}

/**
 * DEPRECATED / DISABLED: Direct token issuance is disabled in favor of `createRewardedAdSession` + AdMob SSV.
 */
exports.issueRewardedAdToken = functions.https.onCall(async () => {
  throw new functions.https.HttpsError(
    "permission-denied",
    "Direct reward token issuance (issueRewardedAdToken) is disabled. Use createRewardedAdSession with Google AdMob SSV."
  );
});

/**
 * DEPRECATED / DISABLED: Client-triggered reward claiming is permanently disabled.
 * Rewards are granted exclusively by the verified Google AdMob SSV callback (`admobRewardedSsvCallback`).
 */
exports.claimRewardedAdBonus = functions.https.onCall(async () => {
  throw new functions.https.HttpsError(
    "permission-denied",
    "Client-triggered reward claiming (claimRewardedAdBonus) is disabled. Rewards are granted exclusively via verified Google AdMob SSV callbacks."
  );
});

/**
 * Creates a server-side PENDING rewarded-ad session (`createRewardedAdSession`) before an AdMob
 * RewardedAd is shown on the client.
 * - Requires Firebase Auth (`context.auth.uid`).
 * - Validates `purpose` against `SERVER_REWARD_CATALOG` (`SWIPES`, `DISCOVER_PROFILES`, `MESSAGES`, `BOOST`).
 * - Generates a cryptographically random, unguessable, one-time `sessionId`.
 * - Enforces the daily reward limit of 5 (`MAX_DAILY_REWARD_CLAIMS = 5`) inside a Firestore transaction
 *   by counting both `claimsCount` (granted rewards today) AND active non-expired `PENDING` reservations
 *   (`claimsCount + activePendingCount < MAX_DAILY_REWARD_CLAIMS`).
 * - Automatically expires stale `PENDING` sessions (`expiresAt <= now`) and releases their reserved slots.
 * - Stores the `PENDING` session in `/rewarded_ad_sessions/{sessionId}`.
 * - NEVER grants any reward directly.
 */
exports.createRewardedAdSession = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const purpose = String((data && data.purpose) || "").toUpperCase().trim();
  if (!Object.prototype.hasOwnProperty.call(SERVER_REWARD_CATALOG, purpose)) {
    throw new functions.https.HttpsError("invalid-argument", `Invalid reward purpose '${purpose}'.`);
  }

  const rewardSpec = SERVER_REWARD_CATALOG[purpose];
  const db = admin.firestore();
  const userRef = db.collection("users").doc(uid);
  const boostRateRef = db.collection("system_locks").doc(`boost_rate_${uid}`);
  const now = Date.now();
  const todayStr = new Date(now).toISOString().slice(0, 10);
  const quotaRef = db.collection("system_locks").doc(`reward_quota_${uid}_${todayStr}`);
  const sessionId = `ssv_${crypto.randomBytes(24).toString("hex")}`;
  const expiresAt = now + REWARD_SESSION_TTL_MS;
  const sessionRef = db.collection("rewarded_ad_sessions").doc(sessionId);

  const txOutcome = await db.runTransaction(async (tx) => {
    const reads = [tx.get(userRef), tx.get(quotaRef)];
    if (purpose === "BOOST") {
      reads.push(tx.get(boostRateRef));
    }
    const [userSnap, quotaSnap, boostRateSnap] = await Promise.all(reads);

    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "User profile not found.");
    }
    const u = userSnap.data() || {};
    if (u.isBanned === true || u.isSuspended === true) {
      throw new functions.https.HttpsError("permission-denied", "Account is not eligible for rewards.");
    }

    if (purpose === "BOOST") {
      if (!isUserApproved(u)) {
        throw new functions.https.HttpsError(
          "permission-denied",
          "Account must be approved to activate profile boost."
        );
      }
      const currentBoostEnd = Number(u.boostEndTime || 0);
      if (currentBoostEnd > now) {
        throw new functions.https.HttpsError("already-exists", "Profile boost is already active.");
      }
      if (boostRateSnap && boostRateSnap.exists) {
        const lastBoostAt = Number(boostRateSnap.data()?.lastBoostAt || 0);
        if (now - lastBoostAt < BOOST_COOLDOWN_MS) {
          throw new functions.https.HttpsError("resource-exhausted", "Boost rate limit cooldown is active.");
        }
      }
    }

    const quotaData = quotaSnap.exists ? quotaSnap.data() || {} : {};
    const claimsToday = Number(quotaData.claimsCount || 0);
    const lastIssuedAt = Number(quotaData.lastIssuedAt || 0);
    const rawReservedMap =
      quotaData.reservedSessions && typeof quotaData.reservedSessions === "object"
        ? quotaData.reservedSessions
        : {};

    // Read all currently reserved session documents inside the transaction before performing writes
    const reservedIds = Object.keys(rawReservedMap).filter((id) => /^ssv_[a-f0-9]{48}$/.test(id));
    const reservedSnaps = await Promise.all(
      reservedIds.map((id) => tx.get(db.collection("rewarded_ad_sessions").doc(id)))
    );

    const activeReservedSessions = {};
    const staleExpiredSessionRefs = [];

    for (let i = 0; i < reservedIds.length; i++) {
      const rId = reservedIds[i];
      const rSnap = reservedSnaps[i];
      if (!rSnap.exists) {
        continue;
      }
      const rData = rSnap.data() || {};
      const rStatus = String(rData.status || "");
      const rExpiresAt = Number(rData.expiresAt || 0);

      if (rStatus === "PENDING") {
        if (rExpiresAt <= now) {
          staleExpiredSessionRefs.push(rSnap.ref);
        } else {
          activeReservedSessions[rId] = {
            sessionId: rId,
            purpose: String(rData.purpose || rawReservedMap[rId]?.purpose || ""),
            createdAt: Number(rData.createdAt || rawReservedMap[rId]?.createdAt || now),
            expiresAt: rExpiresAt,
            previousLastIssuedAt: Number(
              rData.previousLastIssuedAt !== undefined
                ? rData.previousLastIssuedAt
                : rawReservedMap[rId]?.previousLastIssuedAt || 0
            ),
          };
        }
      }
    }

    const activePendingCount = Object.keys(activeReservedSessions).length;

    // Persist any newly expired PENDING sessions and pruned reservations even if quota/cooldown rejects new creation
    for (const staleRef of staleExpiredSessionRefs) {
      tx.update(staleRef, {
        status: "EXPIRED",
        expiredAt: now,
      });
    }

    // Enforce daily reward quota: granted rewards + active non-expired PENDING reservations cannot exceed 5
    if (claimsToday >= MAX_DAILY_REWARD_CLAIMS || claimsToday + activePendingCount >= MAX_DAILY_REWARD_CLAIMS) {
      if (staleExpiredSessionRefs.length > 0) {
        tx.set(
          quotaRef,
          {
            userId: uid,
            date: todayStr,
            claimsCount: claimsToday,
            reservedCount: activePendingCount,
            reservedSessions: activeReservedSessions,
            lastIssuedAt,
            previousLastIssuedAt: Number(quotaData.previousLastIssuedAt || 0),
            lastClaimedAt: Number(quotaData.lastClaimedAt || 0),
          },
          { merge: false }
        );
      }
      return { __quotaReached: true };
    }

    // If BOOST is requested, also reject if an active non-expired PENDING BOOST session already exists
    if (purpose === "BOOST") {
      const hasPendingBoost = Object.values(activeReservedSessions).some(
        (entry) => String(entry.purpose || "").toUpperCase() === "BOOST"
      );
      if (hasPendingBoost) {
        return { __boostAlreadyPending: true };
      }
    }

    if (lastIssuedAt > 0 && now - lastIssuedAt < REWARD_COOLDOWN_MS) {
      return { __cooldownActive: true };
    }

    activeReservedSessions[sessionId] = {
      sessionId,
      purpose,
      createdAt: now,
      expiresAt,
      previousLastIssuedAt: lastIssuedAt,
    };

    const primaryUnitConfig = ALLOWED_ADMOB_REWARDED_AD_UNITS[PRIMARY_REWARDED_AD_UNIT_ID];

    tx.set(sessionRef, {
      sessionId,
      userId: uid,
      purpose,
      status: "PENDING",
      allowedAdUnits: rewardSpec.allowedAdUnits,
      expectedRewardItem: primaryUnitConfig.expectedRewardItem,
      expectedRewardAmount: primaryUnitConfig.expectedRewardAmount,
      expectedSwipes: rewardSpec.bonusSwipes,
      expectedMessages: rewardSpec.bonusMessages,
      isBoostAuthorization: Boolean(rewardSpec.isBoostAuthorization),
      createdAt: now,
      expiresAt,
      previousLastIssuedAt: lastIssuedAt,
      date: todayStr,
    });

    tx.set(
      quotaRef,
      {
        userId: uid,
        date: todayStr,
        claimsCount: claimsToday,
        reservedCount: Object.keys(activeReservedSessions).length,
        reservedSessions: activeReservedSessions,
        lastIssuedAt: now,
        previousLastIssuedAt: lastIssuedAt,
        lastClaimedAt: Number(quotaData.lastClaimedAt || 0),
      },
      { merge: false }
    );

    return { __created: true };
  });

  if (txOutcome && txOutcome.__quotaReached) {
    throw new functions.https.HttpsError("resource-exhausted", "Daily rewarded ad limit reached.");
  }
  if (txOutcome && txOutcome.__boostAlreadyPending) {
    throw new functions.https.HttpsError("already-exists", "A profile boost reward session is already pending.");
  }
  if (txOutcome && txOutcome.__cooldownActive) {
    throw new functions.https.HttpsError("resource-exhausted", "Rewarded ad requested too frequently.");
  }

  return {
    success: true,
    sessionId,
    customData: sessionId,
    userId: uid,
    purpose,
    status: "PENDING",
    expiresAt,
  };
});

/**
 * Cancels an unshown/abandoned `PENDING` rewarded-ad session (`cancelRewardedAdSession`) when the client
 * ad fails to load or show (`onAdNotReady` / `onAdFailedToShowFullScreenContent`).
 * - Transitions the session from `PENDING` to `ABANDONED`.
 * - Atomically releases the session's reserved slot in `/system_locks/reward_quota_${uid}_${date}`
 *   so failed ad loads do not exhaust the user's daily quota of 5 rewards.
 */
exports.cancelRewardedAdSession = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const sessionId = typeof data?.sessionId === "string" ? data.sessionId.trim() : "";
  if (!sessionId || !/^ssv_[a-f0-9]{48}$/.test(sessionId)) {
    throw new functions.https.HttpsError("invalid-argument", "Valid sessionId is required.");
  }

  const db = admin.firestore();
  const sessionRef = db.collection("rewarded_ad_sessions").doc(sessionId);
  const now = Date.now();

  return db.runTransaction(async (tx) => {
    const sessionSnap = await tx.get(sessionRef);
    if (!sessionSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Rewarded ad session not found.");
    }
    const sessionData = sessionSnap.data() || {};
    if (sessionData.userId !== uid) {
      throw new functions.https.HttpsError("permission-denied", "Rewarded ad session ownership mismatch.");
    }

    const currentStatus = String(sessionData.status || "");
    if (currentStatus !== "PENDING") {
      return {
        success: false,
        sessionId,
        status: currentStatus,
      };
    }

    const sessionDate =
      typeof sessionData.date === "string" && /^\d{4}-\d{2}-\d{2}$/.test(sessionData.date)
        ? sessionData.date
        : new Date(Number(sessionData.createdAt || now)).toISOString().slice(0, 10);
    const quotaRef = db.collection("system_locks").doc(`reward_quota_${uid}_${sessionDate}`);
    const quotaSnap = await tx.get(quotaRef);

    tx.update(sessionRef, {
      status: "ABANDONED",
      abandonedAt: now,
    });

    if (quotaSnap.exists) {
      const quotaData = quotaSnap.data() || {};
      const nextReserved = Object.assign(
        {},
        quotaData.reservedSessions && typeof quotaData.reservedSessions === "object"
          ? quotaData.reservedSessions
          : {}
      );
      const currentLastIssued = Number(quotaData.lastIssuedAt || 0);
      const reservedEntry = nextReserved[sessionId] || {};
      const cancelledCreatedAt = Number(sessionData.createdAt || reservedEntry.createdAt || 0);
      const cancelledPrevIssued = Number(
        reservedEntry.previousLastIssuedAt !== undefined
          ? reservedEntry.previousLastIssuedAt
          : sessionData.previousLastIssuedAt !== undefined
          ? sessionData.previousLastIssuedAt
          : quotaData.previousLastIssuedAt || 0
      );

      delete nextReserved[sessionId];

      // Update any remaining reserved session whose previousLastIssuedAt pointed to the cancelled session
      for (const rKey of Object.keys(nextReserved)) {
        const entry = nextReserved[rKey];
        if (entry && typeof entry === "object" && Number(entry.previousLastIssuedAt || 0) === cancelledCreatedAt) {
          nextReserved[rKey] = {
            ...entry,
            previousLastIssuedAt: cancelledPrevIssued,
          };
        }
      }

      const remainingEntries = Object.values(nextReserved)
        .filter((e) => e && typeof e === "object")
        .sort((a, b) => Number(a.createdAt || 0) - Number(b.createdAt || 0));
      const maxRemainingCreatedAt =
        remainingEntries.length > 0
          ? Number(remainingEntries[remainingEntries.length - 1].createdAt || 0)
          : 0;

      // Never roll back lastIssuedAt on cancellation: preserve the latest cooldown timestamp
      // across currentLastIssued, remaining active sessions, and the cancelled session so cooldown cannot be bypassed.
      const nextLastIssuedAt = Math.max(currentLastIssued, maxRemainingCreatedAt, cancelledCreatedAt);

      let nextPreviousLastIssuedAt;
      if (remainingEntries.length >= 2) {
        nextPreviousLastIssuedAt = Number(remainingEntries[remainingEntries.length - 2].createdAt || 0);
      } else if (remainingEntries.length === 1) {
        nextPreviousLastIssuedAt = Number(remainingEntries[0].previousLastIssuedAt || 0);
      } else {
        nextPreviousLastIssuedAt = Math.max(Number(quotaData.previousLastIssuedAt || 0), cancelledPrevIssued);
      }

      tx.set(
        quotaRef,
        {
          userId: uid,
          date: sessionDate,
          claimsCount: Number(quotaData.claimsCount || 0),
          reservedCount: Object.keys(nextReserved).length,
          reservedSessions: nextReserved,
          lastIssuedAt: nextLastIssuedAt,
          previousLastIssuedAt: nextPreviousLastIssuedAt,
          lastClaimedAt: Number(quotaData.lastClaimedAt || 0),
        },
        { merge: false }
      );
    }

    return {
      success: true,
      sessionId,
      status: "ABANDONED",
    };
  });
});

/**
 * Core processor for Google AdMob Server-Side Verification (SSV) callbacks.
 * - Parses callback parameters strictly from the raw signed query string (`parseAdMobSsvRequest`).
 * - Verifies Google's ECDSA-SHA256 signature over the exact original signed bytes preceding `&signature=`.
 * - After ECDSA verification, requires non-empty `custom_data`, `user_id`, `transaction_id`, `timestamp`,
 *   `ad_unit`, `reward_amount`, and `reward_item`.
 * - Enforces explicit server-side allowlist for the two configured rewarded ad unit IDs:
 *   `ca-app-pub-5099694882796983/3324514369` and `ca-app-pub-5099694882796983/5534983962`.
 * - Validates `reward_item` and `reward_amount` against the static AdMob Console configuration for that ad unit
 *   (`expectedRewardItem = "reward"`, `expectedRewardAmount = 1`), and validates that the ad unit is mapped
 *   to the session's `purpose`.
 * - Parses Google's signed `timestamp` as epoch milliseconds and validates that the reward event occurred within
 *   the session's valid time window (`[createdAt - SSV_CLOCK_SKEW_TOLERANCE_MS, expiresAt]`), allowing a
 *   reasonable callback delivery grace period (`SSV_CALLBACK_DELIVERY_GRACE_MS`) for delayed network delivery.
 * - Persists `EXPIRED` or `REJECTED` session status inside the transaction and releases reserved quota slots
 *   before throwing the appropriate HTTP error outside the transaction.
 * - Enforces idempotency via `system_locks/admob_ssv_tx_${transactionId}` and grants only fixed server-defined rewards.
 */
async function processAdMobSsvCallbackRequest(req) {
  if (req && req.method && String(req.method).toUpperCase() !== "GET") {
    throw new functions.https.HttpsError("invalid-argument", "AdMob SSV callback requires HTTP GET.");
  }

  const parsed = parseAdMobSsvRequest(req);
  if (!parsed.validFormat) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      parsed.errorReason ||
        "Malformed AdMob SSV callback query string: missing signed data, signature, or key_id."
    );
  }

  const { signedContentBytes, signature, keyId, parsedQuery } = parsed;
  const now = Date.now();

  // 1. Fetch/cache Google AdMob verifier public key for key_id (fails closed if network fails)
  const publicKeyPem = await getAdMobVerifierPublicKeyPem(keyId, now);

  // 2. Cryptographically verify ECDSA-SHA256 signature over exact query string bytes before &signature=
  if (!verifyAdMobEcdsaSignature(signedContentBytes, signature, publicKeyPem)) {
    throw new functions.https.HttpsError("unauthenticated", "Invalid AdMob SSV ECDSA signature.");
  }

  // 3. After successful ECDSA verification, require non-empty custom_data, user_id, transaction_id,
  //    timestamp, ad_unit, reward_amount, and reward_item.
  const sessionId = parsedQuery.custom_data !== undefined ? String(parsedQuery.custom_data).trim() : "";
  const callbackUserId = parsedQuery.user_id !== undefined ? String(parsedQuery.user_id).trim() : "";
  const transactionId = parsedQuery.transaction_id !== undefined ? String(parsedQuery.transaction_id).trim() : "";
  const callbackTimestampStr = parsedQuery.timestamp !== undefined ? String(parsedQuery.timestamp).trim() : "";
  const callbackAdUnit = parsedQuery.ad_unit !== undefined ? String(parsedQuery.ad_unit).trim() : "";
  const callbackRewardAmountStr = parsedQuery.reward_amount !== undefined ? String(parsedQuery.reward_amount).trim() : "";
  const callbackRewardItem = parsedQuery.reward_item !== undefined ? String(parsedQuery.reward_item).trim() : "";

  const requiredCallbackFields = [
    ["custom_data", sessionId],
    ["user_id", callbackUserId],
    ["transaction_id", transactionId],
    ["timestamp", callbackTimestampStr],
    ["ad_unit", callbackAdUnit],
    ["reward_amount", callbackRewardAmountStr],
    ["reward_item", callbackRewardItem],
  ];
  for (const [fieldName, fieldVal] of requiredCallbackFields) {
    if (!fieldVal) {
      throw new functions.https.HttpsError(
        "invalid-argument",
        `Missing or empty required AdMob SSV callback parameter '${fieldName}'.`
      );
    }
  }

  if (transactionId.length > 256 || !/^[a-zA-Z0-9._:-]+$/.test(transactionId)) {
    throw new functions.https.HttpsError("invalid-argument", "Invalid AdMob SSV transaction_id.");
  }
  if (!/^ssv_[a-f0-9]{48}$/.test(sessionId)) {
    throw new functions.https.HttpsError("invalid-argument", "Invalid AdMob SSV custom_data session ID.");
  }

  // 4. Validate ad_unit against explicit server-side allowlist of the two configured rewarded ad unit IDs
  if (!Object.prototype.hasOwnProperty.call(ALLOWED_ADMOB_REWARDED_AD_UNITS, callbackAdUnit)) {
    throw new functions.https.HttpsError("permission-denied", `Unauthorized AdMob ad_unit '${callbackAdUnit}'.`);
  }
  const adUnitConfig = ALLOWED_ADMOB_REWARDED_AD_UNITS[callbackAdUnit];

  // 5. Parse and validate reward_amount and reward_item against the static AdMob Console configuration for this ad_unit
  if (!/^\d+$/.test(callbackRewardAmountStr)) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      "Invalid AdMob SSV reward_amount: must be a positive integer."
    );
  }
  const callbackRewardAmount = Number(callbackRewardAmountStr);
  if (!Number.isSafeInteger(callbackRewardAmount) || callbackRewardAmount <= 0) {
    throw new functions.https.HttpsError("invalid-argument", "Invalid AdMob SSV reward_amount.");
  }
  if (callbackRewardItem !== adUnitConfig.expectedRewardItem) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      `AdMob SSV reward_item '${callbackRewardItem}' does not match configured reward_item '${adUnitConfig.expectedRewardItem}' for ad_unit '${callbackAdUnit}'.`
    );
  }
  if (callbackRewardAmount !== adUnitConfig.expectedRewardAmount) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      `AdMob SSV reward_amount '${callbackRewardAmount}' does not match configured reward_amount '${adUnitConfig.expectedRewardAmount}' for ad_unit '${callbackAdUnit}'.`
    );
  }

  // 6. Parse Google's signed timestamp as epoch milliseconds and reject non-numeric or future timestamps
  if (!/^\d+$/.test(callbackTimestampStr)) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      "Invalid AdMob SSV timestamp: must be epoch milliseconds."
    );
  }
  const eventTimestampMs = Number(callbackTimestampStr);
  if (!Number.isSafeInteger(eventTimestampMs) || eventTimestampMs <= 0) {
    throw new functions.https.HttpsError("invalid-argument", "Invalid AdMob SSV timestamp.");
  }
  if (eventTimestampMs > now + SSV_CLOCK_SKEW_TOLERANCE_MS) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      "Invalid AdMob SSV timestamp: timestamp is in the future."
    );
  }

  const db = admin.firestore();
  const txLockRef = db.collection("system_locks").doc(`admob_ssv_tx_${transactionId}`);
  const sessionRef = db.collection("rewarded_ad_sessions").doc(sessionId);

  const txOutcome = await db.runTransaction(async (tx) => {
    const [txLockSnap, sessionSnap] = await Promise.all([
      tx.get(txLockRef),
      tx.get(sessionRef),
    ]);

    if (txLockSnap.exists) {
      throw new functions.https.HttpsError(
        "already-exists",
        `Duplicate AdMob SSV transaction_id '${transactionId}'.`
      );
    }

    if (!sessionSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Unknown rewarded ad session.");
    }

    const sessionData = sessionSnap.data() || {};
    const uid = String(sessionData.userId || "").trim();
    const purpose = String(sessionData.purpose || "").toUpperCase().trim();
    const status = String(sessionData.status || "");
    const createdAt = Number(sessionData.createdAt || 0);
    const expiresAt = Number(sessionData.expiresAt || 0);

    if (!uid || !Object.prototype.hasOwnProperty.call(SERVER_REWARD_CATALOG, purpose)) {
      throw new functions.https.HttpsError("failed-precondition", "Corrupted rewarded ad session record.");
    }

    if (status === "EXPIRED") {
      throw new functions.https.HttpsError("deadline-exceeded", "Rewarded ad session has expired.");
    }

    if (status !== "PENDING") {
      throw new functions.https.HttpsError(
        "already-exists",
        `Rewarded ad session '${sessionId}' has already been processed (status=${status}).`
      );
    }

    // Require user_id to exactly match the UID stored in the rewarded session
    if (callbackUserId !== uid) {
      throw new functions.https.HttpsError(
        "permission-denied",
        "AdMob SSV user_id does not match session owner UID."
      );
    }

    const rewardSpec = SERVER_REWARD_CATALOG[purpose];
    const allowedAdUnitsForPurpose = Array.isArray(sessionData.allowedAdUnits)
      ? sessionData.allowedAdUnits
      : rewardSpec.allowedAdUnits;
    if (!allowedAdUnitsForPurpose.includes(callbackAdUnit)) {
      throw new functions.https.HttpsError(
        "permission-denied",
        `AdMob ad_unit '${callbackAdUnit}' is not permitted for session purpose '${purpose}'.`
      );
    }

    // Validate session-level expected static reward item/amount if present on the session record
    if (
      typeof sessionData.expectedRewardItem === "string" &&
      sessionData.expectedRewardItem.length > 0 &&
      callbackRewardItem !== sessionData.expectedRewardItem
    ) {
      throw new functions.https.HttpsError(
        "invalid-argument",
        `AdMob SSV reward_item '${callbackRewardItem}' does not match session expectedRewardItem '${sessionData.expectedRewardItem}'.`
      );
    }
    if (
      sessionData.expectedRewardAmount !== undefined &&
      Number(sessionData.expectedRewardAmount) !== callbackRewardAmount
    ) {
      throw new functions.https.HttpsError(
        "invalid-argument",
        `AdMob SSV reward_amount '${callbackRewardAmount}' does not match session expectedRewardAmount '${sessionData.expectedRewardAmount}'.`
      );
    }

    const todayStr = new Date(now).toISOString().slice(0, 10);
    const sessionDateStr =
      typeof sessionData.date === "string" && /^\d{4}-\d{2}-\d{2}$/.test(sessionData.date)
        ? sessionData.date
        : todayStr;
    const userRef = db.collection("users").doc(uid);
    const usageRef = userRef.collection("usage").doc("daily");
    const quotaRef = db.collection("system_locks").doc(`reward_quota_${uid}_${sessionDateStr}`);
    const boostRateRef = db.collection("system_locks").doc(`boost_rate_${uid}`);

    const reads = [tx.get(userRef), tx.get(quotaRef)];
    if (purpose === "BOOST") {
      reads.push(tx.get(boostRateRef));
    }
    const [userSnap, quotaSnap, boostRateSnap] = await Promise.all(reads);

    const quotaData = quotaSnap.exists ? quotaSnap.data() || {} : {};
    const claimsToday = Number(quotaData.claimsCount || 0);
    const nextReservedSessions = Object.assign(
      {},
      quotaData.reservedSessions && typeof quotaData.reservedSessions === "object"
        ? quotaData.reservedSessions
        : {}
    );
    delete nextReservedSessions[sessionId];

    // Session expiration & timestamp window validation:
    // - A session is expired if callback arrival `now` is past `expiresAt + SSV_CALLBACK_DELIVERY_GRACE_MS`,
    //   OR if `now > expiresAt` and the signed reward event itself occurred after `expiresAt`.
    // - Persist status = "EXPIRED", release its reservation in quotaRef, and return from the transaction
    //   so Firestore commits the update, then throw deadline-exceeded (HTTP 410) outside the transaction.
    const isPastGraceWindow = now > expiresAt + SSV_CALLBACK_DELIVERY_GRACE_MS;
    const isSessionExpiredAtEvent = now > expiresAt && eventTimestampMs > expiresAt;
    if (isPastGraceWindow || isSessionExpiredAtEvent) {
      tx.update(sessionRef, {
        status: "EXPIRED",
        expiredAt: now,
      });
      if (quotaSnap.exists) {
        tx.set(
          quotaRef,
          {
            userId: uid,
            date: sessionDateStr,
            claimsCount: claimsToday,
            reservedCount: Object.keys(nextReservedSessions).length,
            reservedSessions: nextReservedSessions,
            lastIssuedAt: Number(quotaData.lastIssuedAt || 0),
            previousLastIssuedAt: Number(quotaData.previousLastIssuedAt || 0),
            lastClaimedAt: Number(quotaData.lastClaimedAt || 0),
          },
          { merge: false }
        );
      }
      return {
        __expiredSession: true,
        sessionId,
        expiredAt: now,
      };
    }

    // Validate that the signed reward event occurred within the session's valid time window
    if (eventTimestampMs < createdAt - SSV_CLOCK_SKEW_TOLERANCE_MS) {
      throw new functions.https.HttpsError(
        "invalid-argument",
        "Invalid AdMob SSV timestamp: reward event timestamp predates session creation."
      );
    }
    if (eventTimestampMs > expiresAt) {
      throw new functions.https.HttpsError(
        "invalid-argument",
        "Invalid AdMob SSV timestamp: reward event occurred after session expiration."
      );
    }

    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "User profile not found.");
    }
    const u = userSnap.data() || {};
    if (u.isBanned === true || u.isSuspended === true) {
      throw new functions.https.HttpsError("permission-denied", "Account is suspended or banned.");
    }

    if (claimsToday >= MAX_DAILY_REWARD_CLAIMS) {
      tx.update(sessionRef, {
        status: "REJECTED",
        rejectedReason: "DAILY_QUOTA_EXCEEDED",
        rejectedAt: now,
      });
      tx.set(
        quotaRef,
        {
          userId: uid,
          date: sessionDateStr,
          claimsCount: claimsToday,
          reservedCount: Object.keys(nextReservedSessions).length,
          reservedSessions: nextReservedSessions,
          lastIssuedAt: Number(quotaData.lastIssuedAt || 0),
          previousLastIssuedAt: Number(quotaData.previousLastIssuedAt || 0),
          lastClaimedAt: Number(quotaData.lastClaimedAt || 0),
        },
        { merge: false }
      );
      return {
        __quotaExceeded: true,
        sessionId,
      };
    }

    let dailySwipesCount = Number(u.dailySwipesCount || 0);
    let bonusSwipesCount = Number(u.bonusSwipesCount || 0);
    let dailyMessagesSentCount = Number(u.dailyMessagesSentCount || 0);
    let bonusMessagesCount = Number(u.bonusMessagesCount || 0);
    let lastDailyBonusDate = String(u.lastDailyBonusDate || "");
    let lastDailyBonusTimestamp = Number(u.lastDailyBonusTimestamp || 0);
    let lastResetTimestamp = Number(u.lastResetTimestamp || 0);
    let boostEndTime = Number(u.boostEndTime || 0);
    let whoLikedMeEndTime = Number(u.whoLikedMeEndTime || 0);
    let rewindEndTime = Number(u.rewindEndTime || 0);
    let passportEndTime = Number(u.passportEndTime || 0);
    let advancedFiltersEndTime = Number(u.advancedFiltersEndTime || 0);
    let callDurationEndTime = Number(u.callDurationEndTime || 0);

    if (now - lastResetTimestamp >= DAILY_RESET_INTERVAL_MS) {
      dailySwipesCount = 0;
      dailyMessagesSentCount = 0;
      lastResetTimestamp = now;
    }

    if (purpose === "BOOST") {
      if (!isUserApproved(u)) {
        throw new functions.https.HttpsError(
          "permission-denied",
          "Account must be approved to activate profile boost."
        );
      }
      if (boostEndTime > now) {
        throw new functions.https.HttpsError("already-exists", "Profile boost is already active.");
      }
      if (boostRateSnap && boostRateSnap.exists) {
        const lastBoostAt = Number(boostRateSnap.data()?.lastBoostAt || 0);
        if (now - lastBoostAt < BOOST_COOLDOWN_MS) {
          throw new functions.https.HttpsError("resource-exhausted", "Boost rate limit cooldown is active.");
        }
      }
      boostEndTime = now + BOOST_DURATION_MS;
      tx.set(
        boostRateRef,
        {
          userId: uid,
          lastBoostAt: now,
          boostEndTime,
          authorizedVia: "ADMOB_SSV",
          sessionId,
          transactionId,
        },
        { merge: true }
      );
    } else if (rewardSpec.unlockField) {
      const unlockExpiry = now + BOOST_DURATION_MS;
      if (rewardSpec.unlockField === "whoLikedMeEndTime") {
        whoLikedMeEndTime = unlockExpiry;
      } else if (rewardSpec.unlockField === "rewindEndTime") {
        rewindEndTime = unlockExpiry;
      } else if (rewardSpec.unlockField === "passportEndTime") {
        passportEndTime = unlockExpiry;
      } else if (rewardSpec.unlockField === "advancedFiltersEndTime") {
        advancedFiltersEndTime = unlockExpiry;
      } else if (rewardSpec.unlockField === "callDurationEndTime") {
        callDurationEndTime = unlockExpiry;
      }
    } else {
      // Strictly grant server-defined fixed catalog amounts (never trusting client/query reward_amount)
      bonusSwipesCount += rewardSpec.bonusSwipes;
      bonusMessagesCount += rewardSpec.bonusMessages;
    }

    const usageUpdates = {
      dailySwipesCount,
      dailyLikesCount: dailySwipesCount,
      bonusSwipesCount,
      dailyMessagesSentCount,
      dailyChatRequestsCount: dailyMessagesSentCount,
      bonusMessagesCount,
      lastDailyBonusDate,
      lastDailyBonusTimestamp,
      lastResetTimestamp,
      boostEndTime,
      whoLikedMeEndTime,
      rewindEndTime,
      passportEndTime,
      advancedFiltersEndTime,
      callDurationEndTime,
      updatedAt: now,
    };

    tx.update(sessionRef, {
      status: "GRANTED",
      grantedAt: now,
      eventTimestampMs,
      adUnit: callbackAdUnit,
      rewardItemVerified: callbackRewardItem,
      rewardAmountVerified: callbackRewardAmount,
      transactionId,
      keyId,
      grantedSwipes: rewardSpec.bonusSwipes,
      grantedMessages: rewardSpec.bonusMessages,
      boostEndTime,
      whoLikedMeEndTime,
      rewindEndTime,
      passportEndTime,
      advancedFiltersEndTime,
      callDurationEndTime,
    });

    tx.set(txLockRef, {
      transactionId,
      sessionId,
      userId: uid,
      purpose,
      adUnit: callbackAdUnit,
      eventTimestampMs,
      keyId,
      grantedSwipes: rewardSpec.bonusSwipes,
      grantedMessages: rewardSpec.bonusMessages,
      boostEndTime,
      processedAt: now,
    });

    tx.set(
      quotaRef,
      {
        userId: uid,
        date: sessionDateStr,
        claimsCount: claimsToday + 1,
        reservedCount: Object.keys(nextReservedSessions).length,
        reservedSessions: nextReservedSessions,
        lastIssuedAt: Number(quotaData.lastIssuedAt || now),
        previousLastIssuedAt: Number(quotaData.previousLastIssuedAt || 0),
        lastClaimedAt: now,
      },
      { merge: false }
    );

    tx.update(userRef, usageUpdates);
    tx.set(usageRef, { userId: uid, ...usageUpdates }, { merge: true });

    return {
      success: true,
      status: "GRANTED",
      sessionId,
      transactionId,
      userId: uid,
      purpose,
      grantedSwipes: rewardSpec.bonusSwipes,
      grantedMessages: rewardSpec.bonusMessages,
      ...usageUpdates,
    };
  });

  if (txOutcome && txOutcome.__expiredSession) {
    throw new functions.https.HttpsError("deadline-exceeded", "Rewarded ad session has expired.");
  }
  if (txOutcome && txOutcome.__quotaExceeded) {
    throw new functions.https.HttpsError("resource-exhausted", "Daily rewarded ad claim limit reached.");
  }

  return txOutcome;
}

/**
 * Official Google AdMob Server-Side Verification (SSV) HTTPS Callback Endpoint (`admobRewardedSsvCallback`).
 */
exports.admobRewardedSsvCallback = functions.https.onRequest(async (req, res) => {
  try {
    const result = await processAdMobSsvCallbackRequest(req);
    res.status(200).json(result);
  } catch (err) {
    const code = err && err.code ? String(err.code) : "internal";
    const statusMap = {
      "invalid-argument": 400,
      "unauthenticated": 401,
      "permission-denied": 403,
      "not-found": 404,
      "already-exists": 409,
      "deadline-exceeded": 410,
      "failed-precondition": 412,
      "resource-exhausted": 429,
      "unavailable": 503,
    };
    const httpStatus = statusMap[code] || 500;
    res.status(httpStatus).json({
      success: false,
      error: err && err.message ? err.message : "SSV verification failed",
      code,
    });
  }
});

/**
 * Read-only Callable (`getRewardedAdSessionStatus`) for the Android client to refresh
 * session and server-authoritative usage state after `onUserEarnedReward`.
 * Never mutates state or grants any reward.
 */
exports.getRewardedAdSessionStatus = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const sessionId = typeof data?.sessionId === "string" ? data.sessionId.trim() : "";
  if (!sessionId || !/^ssv_[a-f0-9]{48}$/.test(sessionId)) {
    throw new functions.https.HttpsError("invalid-argument", "Valid sessionId is required.");
  }

  const db = admin.firestore();
  const sessionRef = db.collection("rewarded_ad_sessions").doc(sessionId);
  const userRef = db.collection("users").doc(uid);

  const [sessionSnap, userSnap] = await Promise.all([
    sessionRef.get(),
    userRef.get(),
  ]);

  if (!sessionSnap.exists) {
    throw new functions.https.HttpsError("not-found", "Rewarded ad session not found.");
  }

  const sessionData = sessionSnap.data() || {};
  if (sessionData.userId !== uid) {
    throw new functions.https.HttpsError("permission-denied", "Rewarded ad session ownership mismatch.");
  }

  const u = userSnap.exists ? userSnap.data() || {} : {};
  const now = Date.now();
  let status = String(sessionData.status || "PENDING");
  if (status === "PENDING" && now > Number(sessionData.expiresAt || 0) + SSV_CALLBACK_DELIVERY_GRACE_MS) {
    status = "EXPIRED";
  }

  return {
    success: status === "GRANTED",
    sessionId,
    userId: uid,
    purpose: String(sessionData.purpose || ""),
    status,
    grantedSwipes: Number(sessionData.grantedSwipes || 0),
    grantedMessages: Number(sessionData.grantedMessages || 0),
    dailySwipesCount: Number(u.dailySwipesCount || 0),
    dailyLikesCount: Number(u.dailySwipesCount || 0),
    bonusSwipesCount: Number(u.bonusSwipesCount || 0),
    dailyMessagesSentCount: Number(u.dailyMessagesSentCount || 0),
    dailyChatRequestsCount: Number(u.dailyMessagesSentCount || 0),
    bonusMessagesCount: Number(u.bonusMessagesCount || 0),
    lastDailyBonusDate: String(u.lastDailyBonusDate || ""),
    lastDailyBonusTimestamp: Number(u.lastDailyBonusTimestamp || 0),
    lastResetTimestamp: Number(u.lastResetTimestamp || 0),
    boostEndTime: Number(u.boostEndTime || 0),
    whoLikedMeEndTime: Number(u.whoLikedMeEndTime || 0),
    rewindEndTime: Number(u.rewindEndTime || 0),
    passportEndTime: Number(u.passportEndTime || 0),
    advancedFiltersEndTime: Number(u.advancedFiltersEndTime || 0),
    callDurationEndTime: Number(u.callDurationEndTime || 0),
  };
});

/**
 * Protected Boost Activation Callable (`activateUserBoost`):
 * Restricted exclusively to active server-verified Premium subscribers.
 * Non-premium ad-based Boost activation is performed exclusively by `admobRewardedSsvCallback`
 * upon verified Google AdMob SSV callback completion.
 */
exports.activateUserBoost = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const db = admin.firestore();
  const userRef = db.collection("users").doc(uid);
  const privRef = userRef.collection("private").doc("details");
  const usageRef = userRef.collection("usage").doc("daily");
  const boostRateRef = db.collection("system_locks").doc(`boost_rate_${uid}`);
  const now = Date.now();

  return await db.runTransaction(async (tx) => {
    const [userSnap, privSnap, boostRateSnap] = await Promise.all([
      tx.get(userRef),
      tx.get(privRef),
      tx.get(boostRateRef),
    ]);

    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "User profile not found.");
    }
    const u = userSnap.data() || {};
    if (!isUserApproved(u)) {
      throw new functions.https.HttpsError("permission-denied", "Account must be approved to activate profile boost.");
    }

    const privData = privSnap && privSnap.exists ? privSnap.data() || {} : {};
    const currentBoostEnd = Number(u.boostEndTime || 0);
    if (currentBoostEnd > now) {
      throw new functions.https.HttpsError("already-exists", "Profile boost is already active.");
    }

    if (boostRateSnap.exists) {
      const lastBoostAt = Number(boostRateSnap.data()?.lastBoostAt || 0);
      if (now - lastBoostAt < BOOST_COOLDOWN_MS) {
        throw new functions.https.HttpsError("resource-exhausted", "Boost rate limit cooldown is active.");
      }
    }

    const isPremium = hasActivePremiumEntitlement(u, privData, now);
    if (!isPremium) {
      throw new functions.https.HttpsError(
        "permission-denied",
        "Boost activation requires an active Premium subscription. Rewarded Ad Boost is activated exclusively via verified Google AdMob SSV callbacks."
      );
    }

    const newBoostEndTime = now + BOOST_DURATION_MS;
    const usageUpdates = {
      boostEndTime: newBoostEndTime,
      updatedAt: now,
    };

    tx.update(userRef, usageUpdates);
    tx.set(usageRef, { userId: uid, ...usageUpdates }, { merge: true });
    tx.set(
      boostRateRef,
      {
        userId: uid,
        lastBoostAt: now,
        boostEndTime: newBoostEndTime,
        authorizedVia: "PREMIUM",
      },
      { merge: true }
    );

    return {
      success: true,
      status: "boost_activated",
      boostEndTime: newBoostEndTime,
      authorizedVia: "PREMIUM",
    };
  });
});

/**
 * ============================================================================
 * HIGH 3 — ATOMIC BACKEND LIKE/SWIPE & MESSAGE CREATION WITH QUOTA ENFORCEMENT
 * ============================================================================
 */

/**
 * Atomic Swipe/Like/Match Callable (`performSwipeAction`):
 * Checks and consumes the user's swipe quota AND creates the Like / Swipe / Match
 * documents inside the same Firestore transaction so usage limits can never be bypassed.
 */
exports.performSwipeAction = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const targetUserId = typeof data?.targetUserId === "string" ? data.targetUserId.trim() : "";
  const rawAction = String((data && data.action) || "LIKE").toUpperCase().trim();
  const isSuperLike = Boolean(data?.isSuperLike) || rawAction === "SUPER_LIKE";
  const action = rawAction === "PASS" ? "PASS" : isSuperLike ? "SUPER_LIKE" : "LIKE";

  if (!targetUserId || targetUserId === uid) {
    throw new functions.https.HttpsError("invalid-argument", "Valid distinct targetUserId is required.");
  }

  if (action !== "PASS") {
    if (await isPairBlockedInFirestore(uid, targetUserId)) {
      throw new functions.https.HttpsError(
        "permission-denied",
        "Cannot like a blocked or hidden user."
      );
    }
  }

  const db = admin.firestore();
  const userRef = db.collection("users").doc(uid);
  const privRef = userRef.collection("private").doc("details");
  const usageRef = userRef.collection("usage").doc("daily");
  const targetRef = db.collection("users").doc(targetUserId);
  const swipeRef = userRef.collection("swipes").doc(targetUserId);
  const rootLikeRef = db.collection("likes").doc(`${uid}_${targetUserId}`);
  const userLikeRef = userRef.collection("likes").doc(targetUserId);
  const targetLikeReceivedRef = targetRef.collection("likes_received").doc(uid);
  const reciprocalRootLikeRef = db.collection("likes").doc(`${targetUserId}_${uid}`);
  const reciprocalReceivedRef = userRef.collection("likes_received").doc(targetUserId);

  const userA = uid < targetUserId ? uid : targetUserId;
  const userB = uid < targetUserId ? targetUserId : uid;
  const matchId = `${userA}_${userB}`;
  const matchRef = db.collection("matches").doc(matchId);
  const convRef = db.collection("conversations").doc(matchId);
  const now = Date.now();

  return await db.runTransaction(async (tx) => {
    const reads = [tx.get(userRef), tx.get(privRef), tx.get(targetRef)];
    if (action !== "PASS") {
      reads.push(tx.get(reciprocalRootLikeRef), tx.get(reciprocalReceivedRef));
    }
    const [userSnap, privSnap, targetSnap, recipRootSnap, recipRecSnap] = await Promise.all(reads);

    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "User profile not found.");
    }
    const u = userSnap.data() || {};
    if (u.isBanned === true || u.isSuspended === true) {
      throw new functions.https.HttpsError("permission-denied", "Account is suspended or banned.");
    }
    if (!isUserApproved(u)) {
      throw new functions.https.HttpsError(
        "permission-denied",
        "Sender account must be approved to perform swipe or like actions."
      );
    }

    if (!targetSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user profile not found.");
    }
    const targetData = targetSnap.data() || {};
    if (targetData.isBanned === true || targetData.isSuspended === true) {
      throw new functions.https.HttpsError("failed-precondition", "Target user is unavailable.");
    }
    if (!isUserApproved(targetData)) {
      throw new functions.https.HttpsError(
        "failed-precondition",
        "Target user account must be approved."
      );
    }

    const privData = privSnap && privSnap.exists ? privSnap.data() || {} : {};

    // Atomically check and consume 1 swipe from daily/bonus quota
    const usageUpdates = applySwipeQuotaConsumption(u, privData, now);
    tx.update(userRef, usageUpdates);
    tx.set(usageRef, { userId: uid, ...usageUpdates }, { merge: true });

    const swipeData = {
      userId: uid,
      targetUserId,
      targetUid: targetUserId,
      action,
      type: action,
      isSuperLike: action === "SUPER_LIKE",
      timestamp: now,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
    };
    tx.set(swipeRef, swipeData, { merge: true });

    if (action === "PASS") {
      tx.delete(rootLikeRef);
      tx.delete(userLikeRef);
      tx.delete(targetLikeReceivedRef);
      return {
        success: true,
        action,
        isMutual: false,
        matchId: "",
        ...usageUpdates,
      };
    }

    const likeData = {
      userId: uid,
      targetUserId,
      fromUid: uid,
      toUid: targetUserId,
      fromUserId: uid,
      toUserId: targetUserId,
      senderId: uid,
      targetId: targetUserId,
      targetUid: targetUserId,
      timestamp: now,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
      type: action,
      isSuperLike: action === "SUPER_LIKE",
    };

    tx.set(rootLikeRef, likeData, { merge: true });
    tx.set(userLikeRef, likeData, { merge: true });
    tx.set(targetLikeReceivedRef, likeData, { merge: true });

    const isMutual = Boolean(
      (recipRootSnap && recipRootSnap.exists) ||
      (recipRecSnap && recipRecSnap.exists)
    );

    if (isMutual) {
      const matchData = {
        matchId,
        userA,
        userB,
        user1Id: userA,
        user2Id: userB,
        userIds: [userA, userB],
        participantIds: [userA, userB],
        createdAt: admin.firestore.FieldValue.serverTimestamp(),
        matchedAt: admin.firestore.FieldValue.serverTimestamp(),
        timestamp: now,
        lastMessage: "You matched! Say hi 👋",
        lastMessageAt: admin.firestore.FieldValue.serverTimestamp(),
        lastMessageTime: now,
        unreadCount: 0,
      };
      tx.set(matchRef, matchData, { merge: true });

      const targetData = targetSnap.data() || {};
      if (isUserApproved(u) && isUserApproved(targetData)) {
        const convData = {
          conversationId: matchId,
          participantIds: [userA, userB],
          participants: [userA, userB],
          user1Id: userA,
          user2Id: userB,
          userA,
          userB,
          createdAt: admin.firestore.FieldValue.serverTimestamp(),
          lastMessage: "You matched! Say hi 👋",
          lastMessageAt: admin.firestore.FieldValue.serverTimestamp(),
          lastMessageTime: now,
          lastMessageSenderId: "",
          unreadCounts: { [userA]: 0, [userB]: 0 },
          updatedAt: admin.firestore.FieldValue.serverTimestamp(),
        };
        tx.set(convRef, convData, { merge: true });
      }
    }

    return {
      success: true,
      action,
      isMutual,
      matchId: isMutual ? matchId : "",
      ...usageUpdates,
    };
  });
});

/**
 * Validates that a canonical match or conversation document contains well-formed participant fields
 * that strictly equal the two distinct expected participants (expectedUserA, expectedUserB).
 * Rejects missing participantIds, wrong array length (!== 2), non-string/duplicate entries,
 * or any mismatched auxiliary participant fields (participants, userIds, userA, userB, user1Id, user2Id).
 */
function hasValidCanonicalParticipants(docData, expectedUserA, expectedUserB) {
  if (!docData || typeof docData !== "object") return false;
  if (
    typeof expectedUserA !== "string" ||
    typeof expectedUserB !== "string" ||
    !expectedUserA ||
    !expectedUserB ||
    expectedUserA === expectedUserB
  ) {
    return false;
  }

  const isExactPairArray = (arr) => {
    if (!Array.isArray(arr) || arr.length !== 2) return false;
    const [p0, p1] = arr;
    if (typeof p0 !== "string" || typeof p1 !== "string" || !p0 || !p1 || p0 === p1) {
      return false;
    }
    return (
      (p0 === expectedUserA && p1 === expectedUserB) ||
      (p0 === expectedUserB && p1 === expectedUserA)
    );
  };

  if (!isExactPairArray(docData.participantIds)) {
    return false;
  }
  if (docData.participants !== undefined && !isExactPairArray(docData.participants)) {
    return false;
  }
  if (docData.userIds !== undefined && !isExactPairArray(docData.userIds)) {
    return false;
  }

  if (docData.userA !== undefined || docData.userB !== undefined) {
    if (docData.userA !== expectedUserA || docData.userB !== expectedUserB) {
      return false;
    }
  }

  if (docData.user1Id !== undefined || docData.user2Id !== undefined) {
    const validOrder =
      (docData.user1Id === expectedUserA && docData.user2Id === expectedUserB) ||
      (docData.user1Id === expectedUserB && docData.user2Id === expectedUserA);
    if (!validOrder) {
      return false;
    }
  }

  const expectedPairId = `${expectedUserA}_${expectedUserB}`;
  if (docData.matchId !== undefined && docData.matchId !== expectedPairId) {
    return false;
  }
  if (docData.conversationId !== undefined && docData.conversationId !== expectedPairId) {
    return false;
  }

  return true;
}

/**
 * Atomic Chat Message Creation + Quota Enforcement Callable (`sendChatMessageSecure`):
 * Verifies sender/recipient approval, canonical match participant membership, bidirectional blocks/hiddenUsers,
 * checks and consumes the sender's daily/bonus message quota, and creates the message
 * document inside a single Firestore transaction.
 */
exports.sendChatMessageSecure = functions.https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const senderId = context.auth.uid;
  const targetUserId = typeof data?.targetUserId === "string" ? data.targetUserId.trim() : "";
  const rawText = typeof data?.text === "string" ? data.text.trim() : "";
  const typeUpper = String((data && data.type) || "TEXT").toUpperCase().trim();
  const mediaUrl = data?.mediaUrl ? String(data.mediaUrl).trim() : null;
  const voiceDurationSec = Number(data?.voiceDurationSec || 0);

  if (!targetUserId || targetUserId === senderId) {
    throw new functions.https.HttpsError("invalid-argument", "Valid distinct targetUserId is required.");
  }
  if (!["TEXT", "IMAGE", "VOICE"].includes(typeUpper)) {
    throw new functions.https.HttpsError("invalid-argument", `Unsupported message type '${typeUpper}'.`);
  }
  if (typeUpper === "TEXT" && (rawText.length < 1 || rawText.length > 5000)) {
    throw new functions.https.HttpsError("invalid-argument", "Message text must be between 1 and 5000 characters.");
  }
  if (mediaUrl && (mediaUrl.length > 2048 || !mediaUrl.startsWith("https://"))) {
    throw new functions.https.HttpsError("invalid-argument", "mediaUrl must be a valid HTTPS URL.");
  }
  if (!Number.isFinite(voiceDurationSec) || voiceDurationSec < 0 || voiceDurationSec > 600) {
    throw new functions.https.HttpsError("invalid-argument", "Invalid voiceDurationSec.");
  }

  if (await isPairBlockedInFirestore(senderId, targetUserId)) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Cannot send message due to block or hidden user setting."
    );
  }

  const userA = senderId < targetUserId ? senderId : targetUserId;
  const userB = senderId < targetUserId ? targetUserId : senderId;
  const convId = `${userA}_${userB}`;
  const now = Date.now();
  const requestedMsgId = typeof data?.messageId === "string" && /^msg_[a-zA-Z0-9_]+$/.test(data.messageId)
    ? data.messageId
    : `msg_${now}_${crypto.randomBytes(4).toString("hex")}`;

  const db = admin.firestore();
  const senderRef = db.collection("users").doc(senderId);
  const privRef = senderRef.collection("private").doc("details");
  const usageRef = senderRef.collection("usage").doc("daily");
  const receiverRef = db.collection("users").doc(targetUserId);
  const matchRef = db.collection("matches").doc(convId);
  const convRef = db.collection("conversations").doc(convId);
  const msgRef = convRef.collection("messages").doc(requestedMsgId);

  return await db.runTransaction(async (tx) => {
    const [senderSnap, privSnap, receiverSnap, matchSnap, convSnap] = await Promise.all([
      tx.get(senderRef),
      tx.get(privRef),
      tx.get(receiverRef),
      tx.get(matchRef),
      tx.get(convRef),
    ]);

    if (!senderSnap.exists || !isUserApproved(senderSnap.data())) {
      throw new functions.https.HttpsError("permission-denied", "Sender account must be approved to send messages.");
    }
    if (!receiverSnap.exists || !isUserApproved(receiverSnap.data())) {
      throw new functions.https.HttpsError("failed-precondition", "Recipient account must be approved to receive messages.");
    }
    if (!matchSnap.exists) {
      throw new functions.https.HttpsError("failed-precondition", "Cannot send message without an active match.");
    }
    if (!hasValidCanonicalParticipants(matchSnap.data(), userA, userB)) {
      throw new functions.https.HttpsError(
        "permission-denied",
        "Match participant validation failed: sender and receiver do not match canonical match participants."
      );
    }
    if (convSnap.exists && !hasValidCanonicalParticipants(convSnap.data(), userA, userB)) {
      throw new functions.https.HttpsError(
        "permission-denied",
        "Conversation participant validation failed: malformed or unauthorized conversation participants."
      );
    }

    const senderData = senderSnap.data() || {};
    const privData = privSnap && privSnap.exists ? privSnap.data() || {} : {};

    // Atomically check and consume 1 message from daily/bonus quota
    const usageUpdates = applyMessageQuotaConsumption(senderData, privData, now);
    tx.update(senderRef, usageUpdates);
    tx.set(usageRef, { userId: senderId, ...usageUpdates }, { merge: true });

    const displayContent =
      typeUpper === "IMAGE"
        ? "📷 Shared a photo"
        : typeUpper === "VOICE"
        ? `🎙️ Voice note (${voiceDurationSec}s)`
        : rawText;

    const convUpdates = {
      conversationId: convId,
      participantIds: [userA, userB],
      participants: [userA, userB],
      user1Id: userA,
      user2Id: userB,
      userA,
      userB,
      lastMessage: displayContent,
      lastMessageAt: admin.firestore.FieldValue.serverTimestamp(),
      lastMessageTime: admin.firestore.FieldValue.serverTimestamp(),
      lastMessageSenderId: senderId,
      updatedAt: admin.firestore.FieldValue.serverTimestamp(),
    };
    if (!convSnap.exists) {
      convUpdates.createdAt = admin.firestore.FieldValue.serverTimestamp();
      convUpdates.unreadCounts = { [userA]: 0, [userB]: 0 };
    }

    const messagePayload = {
      messageId: requestedMsgId,
      id: requestedMsgId,
      conversationId: convId,
      senderId,
      fromUid: senderId,
      receiverId: targetUserId,
      toUid: targetUserId,
      text: rawText,
      messageText: rawText,
      status: "SENT",
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
      timestamp: admin.firestore.FieldValue.serverTimestamp(),
      mediaUrl: mediaUrl || null,
      type: typeUpper,
      voiceDurationSec,
      isDelivered: false,
      isRead: false,
      seen: false,
      isSeen: false,
      seenAt: null,
      isUnsent: false,
      deletedForUsers: [],
    };

    tx.set(convRef, convUpdates, { merge: true });
    tx.set(msgRef, messagePayload);

    return {
      success: true,
      conversationId: convId,
      messageId: requestedMsgId,
      timestamp: now,
      ...usageUpdates,
    };
  });
});

/**
 * ============================================================================
 * CRITICAL 1 — REAL GOOGLE PLAY PURCHASE VERIFICATION (purchases.subscriptionsv2.get)
 * ============================================================================
 */
const PRODUCT_ID_TO_SUBSCRIPTION_TYPE = {
  monthly: "monthly",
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
  // Matang Connect Play Console subscription Product ID ("sparkmeet_premium").
  // Supports Monthly (₹149), Quarterly (₹299), and Yearly (₹799) base plans under
  // productId "sparkmeet_premium". Actual Play Console basePlanId values are not stored
  // in the repo; add specific basePlanId overrides if per-plan tier strings are needed later.
  sparkmeet_premium: "MATANG_PREMIUM",
};

const ACTIVE_PLAY_SUBSCRIPTION_STATES = new Set([
  "SUBSCRIPTION_STATE_ACTIVE",
  "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
]);

function base64UrlEncode(input) {
  const buf = Buffer.isBuffer(input) ? input : Buffer.from(String(input), "utf8");
  return buf
    .toString("base64")
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

const PLAY_PUBLISHER_API_SCOPE =
  "https://www.googleapis.com/auth/androidpublisher";

let googleAuthClientInstance = null;

function getGooglePlayAuthClient() {
  if (!googleAuthClientInstance) {
    googleAuthClientInstance = new GoogleAuth({
      scopes: [PLAY_PUBLISHER_API_SCOPE],
    });
  }
  return googleAuthClientInstance;
}

function _setGooglePlayAuthClientForTesting(customAuth) {
  googleAuthClientInstance = customAuth;
}

function httpsJsonRequest(urlString, options = {}, bodyString = null) {
  return new Promise((resolve, reject) => {
    const urlObj = new URL(urlString);
    const req = https.request(
      {
        hostname: urlObj.hostname,
        port: urlObj.port || 443,
        path: urlObj.pathname + urlObj.search,
        method: options.method || "GET",
        headers: options.headers || {},
        timeout: 10000,
      },
      (res) => {
        let raw = "";
        res.on("data", (chunk) => {
          raw += chunk;
        });
        res.on("end", () => {
          let parsed = {};
          try {
            parsed = raw ? JSON.parse(raw) : {};
          } catch (_) {
            parsed = { raw };
          }
          resolve({ statusCode: res.statusCode || 500, body: parsed });
        });
      }
    );
    req.on("error", (err) => reject(err));
    req.on("timeout", () => {
      req.destroy(new Error("Google Play API request timed out"));
    });
    if (bodyString) {
      req.write(bodyString);
    }
    req.end();
  });
}

/**
 * Default production Google Play Android Publisher API client calling:
 * - Application Default Credentials (ADC) token generation via google-auth-library
 * - `purchases.subscriptionsv2.get` (`https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{packageName}/purchases/subscriptionsv2/tokens/{token}`)
 * - `purchases.subscriptions.acknowledge` when acknowledgementState is pending
 */
async function defaultGooglePlayPurchaseVerifier({ packageName, purchaseToken }) {
  const auth = getGooglePlayAuthClient();
  let accessToken;
  try {
    accessToken = await auth.getAccessToken();
  } catch (authErr) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      `Google Application Default Credentials (ADC) authentication failed: ${authErr.message || "Unable to acquire access token"}. Failing closed.`
    );
  }

  if (!accessToken || typeof accessToken !== "string" || accessToken.trim().length === 0) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      "Google Application Default Credentials (ADC) returned an empty access token for Android Publisher API. Failing closed."
    );
  }

  const subV2Url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(packageName)}/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchaseToken)}`;
  const subRes = await httpsJsonRequest(subV2Url, {
    method: "GET",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      Accept: "application/json",
    },
  });

  if (subRes.statusCode !== 200 || !subRes.body) {
    throw new Error(`purchases.subscriptionsv2.get failed with HTTP ${subRes.statusCode}`);
  }

  const subscriptionV2 = subRes.body;

  // Acknowledge pending subscription server-side if active
  if (
    subscriptionV2.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING" &&
    ACTIVE_PLAY_SUBSCRIPTION_STATES.has(subscriptionV2.subscriptionState) &&
    Array.isArray(subscriptionV2.lineItems) &&
    subscriptionV2.lineItems[0]?.productId
  ) {
    const productId = subscriptionV2.lineItems[0].productId;
    const ackUrl = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(packageName)}/purchases/subscriptions/${encodeURIComponent(productId)}/tokens/${encodeURIComponent(purchaseToken)}:acknowledge`;
    const ackRes = await httpsJsonRequest(
      ackUrl,
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
        },
      },
      JSON.stringify({})
    );
    if (ackRes.statusCode !== 200 && ackRes.statusCode !== 204) {
      throw new Error(`Failed to acknowledge Google Play subscription (HTTP ${ackRes.statusCode})`);
    }
    subscriptionV2.acknowledgementState = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED";
  }

  return subscriptionV2;
}

let googlePlayVerifierImpl = defaultGooglePlayPurchaseVerifier;

function _setGooglePlayVerifierForTesting(customFn) {
  googlePlayVerifierImpl = customFn || defaultGooglePlayPurchaseVerifier;
}

/**
 * Trusted Backend Subscription & Entitlement Verification Callable (`verifyAndActivateSubscription`):
 * - Uses Google Cloud Application Default Credentials (ADC) with Android Publisher API scope.
 * - Runtime service account: sparkmeet-play-billing@zivox-430e7.iam.gserviceaccount.com
 * - Never trusts client-provided purchaseTime, expiryTime, productId, subscriptionType, or purchaseToken as proof of payment.
 * - Verifies purchaseToken via Google Play Android Publisher API (purchases.subscriptionsv2.get).
 * - Validates package name, product ID, subscription state, purchase ownership (externalAccountIdentifiers),
 *   expiry timestamp, and acknowledgement state.
 * - Prevents token replay across accounts and handles renewals, cancellations, refunds, and expired subscriptions.
 */
exports.verifyAndActivateSubscription = functions
  .runWith({ serviceAccount: PLAY_BILLING_RUNTIME_SERVICE_ACCOUNT })
  .https.onCall(async (data, context) => {
  if (!context.auth || !context.auth.uid) {
    throw new functions.https.HttpsError("unauthenticated", "Authentication required.");
  }

  const uid = context.auth.uid;
  const cleanToken = typeof data?.purchaseToken === "string" ? data.purchaseToken.trim() : "";
  const clientPackageName = typeof data?.packageName === "string" ? data.packageName.trim() : EXPECTED_PACKAGE_NAME;

  if (clientPackageName !== EXPECTED_PACKAGE_NAME) {
    throw new functions.https.HttpsError(
      "permission-denied",
      `Invalid package name '${clientPackageName}'. Expected '${EXPECTED_PACKAGE_NAME}'.`
    );
  }

  if (!cleanToken || cleanToken.length < 16 || cleanToken.length > 512) {
    throw new functions.https.HttpsError("invalid-argument", "Valid purchaseToken is required.");
  }

  // 1. Call Google Play Android Publisher API via ADC (purchases.subscriptionsv2.get)
  let playSub;
  try {
    playSub = await googlePlayVerifierImpl({
      packageName: EXPECTED_PACKAGE_NAME,
      purchaseToken: cleanToken,
    });
  } catch (apiErr) {
    if (apiErr instanceof functions.https.HttpsError) throw apiErr;
    throw new functions.https.HttpsError(
      "unavailable",
      `Google Play purchase verification failed: ${apiErr.message || "API error"}. Failing closed.`
    );
  }

  if (!playSub || typeof playSub !== "object") {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Invalid response from Google Play Developer API."
    );
  }

  // 2. Validate package name if returned in response
  if (playSub.packageName && playSub.packageName !== EXPECTED_PACKAGE_NAME) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Google Play purchase record package name mismatch."
    );
  }

  // 4. Validate purchase ownership via externalAccountIdentifiers
  const extIds = playSub.externalAccountIdentifiers || {};
  const ownerAccountId =
    extIds.obfuscatedExternalAccountId ||
    extIds.obfuscatedExternalProfileId ||
    playSub.obfuscatedExternalAccountId ||
    "";
  if (!ownerAccountId || ownerAccountId !== uid) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Purchase ownership verification failed: obfuscatedExternalAccountId does not match authenticated user."
    );
  }

  // 5. Validate lineItems & product ID from Google Play response (never trust client productId/subscriptionType)
  if (!Array.isArray(playSub.lineItems) || playSub.lineItems.length === 0) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      "Google Play subscription record contains no lineItems."
    );
  }
  const primaryLineItem = playSub.lineItems[0] || {};
  const verifiedProductId = String(primaryLineItem.productId || "").trim();
  const verifiedSubType = PRODUCT_ID_TO_SUBSCRIPTION_TYPE[verifiedProductId.toLowerCase()];
  if (!verifiedProductId || !verifiedSubType) {
    throw new functions.https.HttpsError(
      "permission-denied",
      `Unrecognized or unauthorized Google Play productId '${verifiedProductId}'.`
    );
  }

  const now = Date.now();
  const verifiedPurchaseTime = playSub.startTime ? Date.parse(playSub.startTime) : now;
  const verifiedExpiryTime = primaryLineItem.expiryTime ? Date.parse(primaryLineItem.expiryTime) : 0;
  const subscriptionState = String(playSub.subscriptionState || "");
  const acknowledgementState = String(playSub.acknowledgementState || "");
  const isAutoRenewing = Boolean(primaryLineItem.autoRenewingPlan && primaryLineItem.autoRenewingPlan.autoRenewEnabled);
  const linkedPurchaseToken = typeof playSub.linkedPurchaseToken === "string" ? playSub.linkedPurchaseToken.trim() : "";

  const isStateActive = ACTIVE_PLAY_SUBSCRIPTION_STATES.has(subscriptionState);
  const isNotExpired = Number.isFinite(verifiedExpiryTime) && verifiedExpiryTime > now;
  const isAcknowledged = acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED";

  const db = admin.firestore();
  const tokenLockRef = db.collection("system_locks").doc(`purchase_${cleanToken}`);
  const linkedLockRef = linkedPurchaseToken ? db.collection("system_locks").doc(`purchase_${linkedPurchaseToken}`) : null;
  const userRef = db.collection("users").doc(uid);
  const privRef = userRef.collection("private").doc("details");
  const subRef = userRef.collection("subscriptions").doc(verifiedSubType);

  // 6. If subscription is expired, cancelled, paused, on hold, revoked/refunded, or unacknowledged:
  // safely revoke/deactivate if previously active for this user, then fail closed.
  if (!isStateActive || !isNotExpired || !isAcknowledged) {
    await db.runTransaction(async (tx) => {
      const [tokenSnap, userSnap] = await Promise.all([
        tx.get(tokenLockRef),
        tx.get(userRef),
      ]);
      if (userSnap.exists && tokenSnap.exists && tokenSnap.data()?.userId === uid) {
        tx.update(userRef, {
          isPremium: false,
          premiumStatus: false,
          premiumType: "",
          updatedAt: now,
        });
        tx.set(
          privRef,
          {
            userId: uid,
            premiumExpiryDate: Number.isFinite(verifiedExpiryTime) ? verifiedExpiryTime : 0,
            updatedAt: now,
          },
          { merge: true }
        );
        tx.set(
          subRef,
          {
            userId: uid,
            productId: verifiedProductId,
            subscriptionType: verifiedSubType,
            purchaseToken: cleanToken,
            expiryTime: Number.isFinite(verifiedExpiryTime) ? verifiedExpiryTime : 0,
            status: subscriptionState || "INACTIVE",
            verifiedByServer: true,
            updatedAt: now,
          },
          { merge: true }
        );
      }
    });

    throw new functions.https.HttpsError(
      "failed-precondition",
      `Subscription cannot be activated (state=${subscriptionState}, expired=${!isNotExpired}, acknowledgement=${acknowledgementState}).`
    );
  }

  // 7. Activate verified subscription inside an atomic Firestore transaction with replay & renewal protection
  await db.runTransaction(async (tx) => {
    const reads = [tx.get(tokenLockRef), tx.get(userRef)];
    if (linkedLockRef) reads.push(tx.get(linkedLockRef));
    const [tokenSnap, userSnap, linkedSnap] = await Promise.all(reads);

    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "User profile not found.");
    }

    if (tokenSnap.exists) {
      const lockOwner = tokenSnap.data()?.userId;
      if (lockOwner && lockOwner !== uid) {
        throw new functions.https.HttpsError(
          "already-exists",
          "Purchase token is already bound to another account."
        );
      }
    }

    if (linkedSnap && linkedSnap.exists) {
      const linkedOwner = linkedSnap.data()?.userId;
      if (linkedOwner && linkedOwner !== uid) {
        throw new functions.https.HttpsError(
          "already-exists",
          "Linked renewal purchase token belongs to another account."
        );
      }
      tx.set(
        linkedLockRef,
        {
          status: "SUPERSEDED",
          supersededBy: cleanToken,
          updatedAt: now,
        },
        { merge: true }
      );
    }

    tx.set(
      tokenLockRef,
      {
        userId: uid,
        packageName: EXPECTED_PACKAGE_NAME,
        productId: verifiedProductId,
        subscriptionType: verifiedSubType,
        purchaseTime: Number.isFinite(verifiedPurchaseTime) ? verifiedPurchaseTime : now,
        expiryTime: verifiedExpiryTime,
        subscriptionState,
        acknowledgementState,
        status: "ACTIVE",
        verifiedAt: now,
      },
      { merge: true }
    );

    tx.update(userRef, {
      isPremium: true,
      premiumStatus: true,
      premiumType: verifiedSubType,
      updatedAt: now,
    });

    tx.set(
      privRef,
      {
        userId: uid,
        premiumExpiryDate: verifiedExpiryTime,
        purchaseToken: cleanToken,
        updatedAt: now,
      },
      { merge: true }
    );

    tx.set(
      subRef,
      {
        userId: uid,
        packageName: EXPECTED_PACKAGE_NAME,
        productId: verifiedProductId,
        subscriptionType: verifiedSubType,
        purchaseToken: cleanToken,
        purchaseTime: Number.isFinite(verifiedPurchaseTime) ? verifiedPurchaseTime : now,
        expiryTime: verifiedExpiryTime,
        isAutoRenewing,
        subscriptionState,
        acknowledgementState,
        status: "ACTIVE",
        verifiedByServer: true,
        updatedAt: now,
      },
      { merge: true }
    );
  });

  return {
    success: true,
    status: "active",
    userId: uid,
    productId: verifiedProductId,
    subscriptionType: verifiedSubType,
    purchaseTime: Number.isFinite(verifiedPurchaseTime) ? verifiedPurchaseTime : now,
    expiryTime: verifiedExpiryTime,
    isAutoRenewing,
    subscriptionState,
  };
});

/**
 * ============================================================================
 * SECURE SPARKMEET ADMIN FUNCTIONS (PHASE 2 + FOURTH/FIFTH PASS HARDENING)
 * ============================================================================
 */

const PRIMARY_ADMIN_EMAIL = "doiphodesatyajeet1@gmail.com";

/**
 * Helper to assert admin claim from caller auth context.
 * Never trusts client params or client-side profile fields (isAdmin, role).
 */
function assertCallerIsAdmin(context) {
  if (!context.auth) {
    throw new functions.https.HttpsError(
      "unauthenticated",
      "Authentication required."
    );
  }
  const token = context.auth.token || {};
  const isAdmin = token.admin === true || token.role === "admin";
  if (!isAdmin) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "Admin custom claim required. Operation denied."
    );
  }
  return context.auth.uid;
}

/**
 * One-Time Secure Bootstrap Callable:
 * Grants custom claim { admin: true, role: "admin" } ONLY to PRIMARY_ADMIN_EMAIL
 * after verifying email address and email verification status in Firebase Auth.
 * Uses an atomic server-side lock in Firestore (system_locks/admin_bootstrap)
 * to ensure bootstrap cannot be repeated or abused by any other account.
 */
exports.bootstrapPrimaryAdmin = functions.https.onCall(async (data, context) => {
  if (!context.auth) {
    throw new functions.https.HttpsError(
      "unauthenticated",
      "Please sign in with Google before requesting admin bootstrap."
    );
  }

  const callerUid = context.auth.uid;
  const userRecord = await admin.auth().getUser(callerUid);

  if (
    !userRecord.email ||
    userRecord.email.toLowerCase().trim() !== PRIMARY_ADMIN_EMAIL.toLowerCase()
  ) {
    throw new functions.https.HttpsError(
      "permission-denied",
      "This account is not authorized as the primary administrator."
    );
  }

  if (!userRecord.emailVerified) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      "Admin email must be verified before granting administrator privileges."
    );
  }

  // Atomic server-side lock using Firestore transaction
  const lockRef = admin.firestore().collection("system_locks").doc("admin_bootstrap");
  await admin.firestore().runTransaction(async (transaction) => {
    const lockSnap = await transaction.get(lockRef);
    if (lockSnap.exists) {
      const lockData = lockSnap.data() || {};
      if (lockData.bootstrapped === true && lockData.adminUid !== callerUid) {
        throw new functions.https.HttpsError(
          "already-exists",
          "Primary admin bootstrap is permanently locked to the registered administrator."
        );
      }
    }
    transaction.set(
      lockRef,
      {
        bootstrapped: true,
        adminUid: callerUid,
        adminEmail: PRIMARY_ADMIN_EMAIL,
        bootstrappedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );
  });

  // Preserve existing custom claims while granting admin privileges
  const existingClaims = userRecord.customClaims || {};
  const newClaims = {
    ...existingClaims,
    admin: true,
    role: "admin",
  };
  await admin.auth().setCustomUserClaims(callerUid, newClaims);

  // Sync role in user document for server consistency
  await admin.firestore().collection("users").doc(callerUid).set(
    {
      role: "admin",
      isAdmin: true,
      updatedAt: Date.now(),
    },
    { merge: true }
  );

  // Append immutable audit record to admin_logs
  await admin.firestore().collection("admin_logs").add({
    adminId: callerUid,
    action: "BOOTSTRAP_PRIMARY_ADMIN",
    targetUserId: callerUid,
    details: `Primary admin claims granted to ${PRIMARY_ADMIN_EMAIL} with server-side atomic lock.`,
    timestamp: Date.now(),
    serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
  });

  return {
    success: true,
    message: "Primary admin custom claims granted and locked successfully.",
    uid: callerUid,
  };
});

/**
 * Callable: Review Verification Request (Approve, Reject, Needs Resubmission, Suspend, Ban)
 * Requires Firebase ID token with custom claim { admin: true }.
 * - Concurrency-safe via Firestore transaction
 * - Requires a valid 18+ private DOB in /users/{targetUserId}/private/details before approving
 * - Fails closed if DOB is missing, invalid, under-18, or if the Firestore read fails
 */
exports.reviewVerificationStatus = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);

  const { targetUserId, newStatus, reason } = data || {};
  if (!targetUserId || typeof targetUserId !== "string") {
    throw new functions.https.HttpsError("invalid-argument", "Valid targetUserId is required.");
  }

  // Prevent admin from accidentally modifying or suspending their own account
  if (targetUserId === adminUid) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      "Admins cannot review, modify, or suspend their own account status."
    );
  }

  const allowedStatuses = [
    "approved",
    "rejected",
    "needs_resubmission",
    "suspended",
    "banned",
    "pending",
    "not_submitted",
  ];
  const sanitizedStatus = (newStatus || "").toLowerCase().trim();
  if (!allowedStatuses.includes(sanitizedStatus)) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      `Invalid status '${sanitizedStatus}'. Allowed: ${allowedStatuses.join(", ")}`
    );
  }

  const allowedTransitions = {
    not_submitted: ["pending", "approved", "rejected"],
    pending: ["approved", "rejected", "needs_resubmission"],
    needs_resubmission: ["pending", "approved", "rejected"],
    approved: ["suspended", "banned", "needs_resubmission"],
    rejected: ["pending", "needs_resubmission", "approved"],
    suspended: ["approved", "banned"],
    banned: ["suspended", "approved"],
  };

  const db = admin.firestore();
  const userDocRef = db.collection("users").doc(targetUserId);
  const privDocRef = userDocRef.collection("private").doc("details");
  const isApproved = sanitizedStatus === "approved";
  const now = Date.now();

  let pvDocRef = null;
  try {
    const pvQuery = await db
      .collection("photo_verifications")
      .where("userId", "==", targetUserId)
      .limit(1)
      .get();
    if (pvQuery && !pvQuery.empty && pvQuery.docs[0]) {
      pvDocRef = pvQuery.docs[0].ref;
    }
  } catch (pvErr) {
    console.warn("Notice checking photo_verifications:", pvErr.message);
  }

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userDocRef);
    if (!userSnap || !userSnap.exists) {
      throw new functions.https.HttpsError("not-found", `User document for ${targetUserId} not found.`);
    }

    const currentStatus = (userSnap.data()?.verificationStatus || "not_submitted").toLowerCase();
    const validTargets = allowedTransitions[currentStatus] || allowedStatuses;
    if (!validTargets.includes(sanitizedStatus)) {
      throw new functions.https.HttpsError(
        "failed-precondition",
        `Invalid status transition from '${currentStatus}' to '${sanitizedStatus}'.`
      );
    }

    // Require valid 18+ private DOB before approving any user; fail closed if missing or read fails
    let verifiedBackendAge = null;
    if (isApproved) {
      let privSnap;
      try {
        privSnap = await tx.get(privDocRef);
      } catch (readErr) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot approve user: failed to read canonical private DOB record."
        );
      }

      if (!privSnap || !privSnap.exists) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot approve user: canonical private DOB record (/users/{uid}/private/details) is missing."
        );
      }

      const privData = privSnap.data() || {};
      const rawDob = privData.birthDate || privData.birthday || privData.dateOfBirth;
      if (!rawDob) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot approve user: birthDate is missing from private details."
        );
      }

      const ageResult = calculateAgeFromDob(rawDob, new Date(now));
      if (!ageResult.valid || !ageResult.isAdult) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot approve user: private DOB indicates user is under 18 or invalid calendar date."
        );
      }
      verifiedBackendAge = ageResult.age;
    }

    const updatePayload = {
      verificationStatus: sanitizedStatus,
      isVerified: isApproved,
      verificationReviewedBy: adminUid,
      verificationReviewedAt: now,
      verificationReviewReason: reason ? String(reason).trim() : "",
      updatedAt: now,
    };

    if (verifiedBackendAge !== null) {
      updatePayload.age = verifiedBackendAge;
    }

    if (sanitizedStatus === "banned") {
      updatePayload.isBanned = true;
    } else if (sanitizedStatus === "suspended") {
      updatePayload.isSuspended = true;
    } else if (isApproved) {
      updatePayload.isBanned = false;
      updatePayload.isSuspended = false;
    }

    tx.update(userDocRef, updatePayload);

    if (pvDocRef) {
      tx.update(pvDocRef, {
        status:
          sanitizedStatus === "approved"
            ? "Approved"
            : sanitizedStatus === "rejected"
            ? "Rejected"
            : "Needs Resubmission",
        reviewedBy: adminUid,
        reviewedAt: now,
        reason: reason ? String(reason).trim() : "",
      });
    }

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: `VERIFICATION_${sanitizedStatus.toUpperCase()}`,
      targetUserId: targetUserId,
      previousStatus: currentStatus,
      newStatus: sanitizedStatus,
      details: reason
        ? String(reason).trim()
        : `Verification transitioned from ${currentStatus} to ${sanitizedStatus}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return {
    success: true,
    targetUserId,
    status: sanitizedStatus,
    reviewedBy: adminUid,
  };
});

/**
 * Callable: Resolve Report
 * Requires Firebase ID token with custom claim { admin: true }.
 * Validates report action against an explicit allowlist.
 * Uses a Firestore transaction so concurrent requests cannot resolve the same report twice.
 */
const ALLOWED_REPORT_ACTIONS = [
  "DISMISSED",
  "WARNED",
  "CONTENT_REMOVED",
  "SUSPENDED",
  "BANNED",
  "RESOLVED",
];

exports.resolveReport = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);

  const { reportId, action, notes } = data || {};
  if (!reportId || typeof reportId !== "string") {
    throw new functions.https.HttpsError("invalid-argument", "Valid reportId is required.");
  }

  const actionUpper = (action || "DISMISSED").toUpperCase().trim();
  if (!ALLOWED_REPORT_ACTIONS.includes(actionUpper)) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      `Action '${actionUpper}' is not allowed. Allowed: ${ALLOWED_REPORT_ACTIONS.join(", ")}`
    );
  }

  const db = admin.firestore();
  const reportRef = db.collection("reports").doc(reportId);
  const now = Date.now();

  await db.runTransaction(async (tx) => {
    const reportSnap = await tx.get(reportRef);
    if (!reportSnap || !reportSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Report not found.");
    }

    const reportData = reportSnap.data() || {};
    if (reportData.isResolved === true || reportData.status === "RESOLVED") {
      throw new functions.https.HttpsError("failed-precondition", "Report has already been resolved.");
    }

    const reportedUserId = reportData.reportedUserId || reportData.reportedUid || "";

    tx.update(reportRef, {
      isResolved: true,
      status: "RESOLVED",
      resolvedBy: adminUid,
      resolutionAction: actionUpper,
      resolutionNotes: notes ? String(notes).trim() : "",
      resolvedAt: now,
    });

    if (reportedUserId && reportedUserId !== adminUid && (actionUpper === "SUSPENDED" || actionUpper === "BANNED")) {
      const reportedUserRef = db.collection("users").doc(reportedUserId);
      const userModUpdate = {
        verificationStatus: actionUpper === "BANNED" ? "banned" : "suspended",
        isVerified: false,
        isSuspended: actionUpper === "SUSPENDED",
        isBanned: actionUpper === "BANNED",
        verificationReviewedBy: adminUid,
        verificationReviewedAt: now,
        verificationReviewReason: notes ? String(notes).trim() : `Report ${reportId}: ${actionUpper}`,
        updatedAt: now,
      };
      tx.set(reportedUserRef, userModUpdate, { merge: true });
    }

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: `REPORT_ACTION_${actionUpper}`,
      targetUserId: reportedUserId,
      details: `Report ${reportId} resolved with action ${actionUpper}. Notes: ${notes ? String(notes).trim() : ""}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, reportId, action: actionUpper };
});

// ===========================================================================
// PHASE 3: AUTHENTICATED ADMIN MUTATION CLOUD FUNCTIONS WITH AUDIT LOGGING
// ===========================================================================

function validateAdminTargetUserId(rawTargetUserId, adminUid, preventSelfTarget = true) {
  const targetUserId = typeof rawTargetUserId === "string" ? rawTargetUserId.trim() : "";
  if (!targetUserId || targetUserId.length > 128 || targetUserId.includes("/")) {
    throw new functions.https.HttpsError("invalid-argument", "Valid targetUserId is required.");
  }
  if (preventSelfTarget && targetUserId === adminUid) {
    throw new functions.https.HttpsError(
      "failed-precondition",
      "Admins cannot perform this administrative mutation on their own account (self-lockout protection)."
    );
  }
  return targetUserId;
}

/**
 * 1. Callable: Ban User (`adminBanUser` / `banUser`)
 */
exports.adminBanUser = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, true);
  const reason =
    typeof data?.reason === "string" && data.reason.trim().length > 0
      ? data.reason.trim().slice(0, 500)
      : "Violation of Community Guidelines";

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const now = Date.now();

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    tx.update(userRef, {
      isBanned: true,
      isVerified: false,
      verificationStatus: "banned",
      bannedReason: reason,
      verificationReviewedBy: adminUid,
      verificationReviewedAt: now,
      verificationReviewReason: reason,
      updatedAt: now,
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "BAN_USER",
      targetUserId,
      details: `Banned user ${targetUserId}. Reason: ${reason}`,
      reason,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, targetUserId, action: "BAN_USER" };
});
exports.banUser = exports.adminBanUser;

/**
 * 2. Callable: Unban User (`adminUnbanUser` / `unbanUser`)
 * Removes the ban flag while preserving the existing verificationStatus (never auto-approves).
 */
exports.adminUnbanUser = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, false);

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const now = Date.now();

  let preservedStatus = "not_submitted";

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    const userData = userSnap.data() || {};
    preservedStatus =
      typeof userData.verificationStatus === "string" && userData.verificationStatus.trim().length > 0
        ? userData.verificationStatus.trim()
        : "not_submitted";

    tx.update(userRef, {
      isBanned: false,
      bannedReason: "",
      verificationReviewedBy: adminUid,
      verificationReviewedAt: now,
      updatedAt: now,
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "UNBAN_USER",
      targetUserId,
      preservedVerificationStatus: preservedStatus,
      details: `Unbanned user ${targetUserId} (preserved verificationStatus='${preservedStatus}')`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return {
    success: true,
    targetUserId,
    verificationStatus: preservedStatus,
    action: "UNBAN_USER",
  };
});
exports.unbanUser = exports.adminUnbanUser;

/**
 * 3. Callable: Suspend User (`adminSuspendUser` / `suspendUser`)
 */
exports.adminSuspendUser = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, true);
  const rawDays = Number(data?.days);
  if (!Number.isFinite(rawDays) || rawDays <= 0 || rawDays > 3650) {
    throw new functions.https.HttpsError("invalid-argument", "Suspension days must be between 1 and 3650.");
  }
  const days = Math.floor(rawDays);

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const now = Date.now();
  const endTimestamp = now + days * 24 * 60 * 60 * 1000;

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    tx.update(userRef, {
      isSuspended: true,
      isVerified: false,
      verificationStatus: "suspended",
      suspensionEndTimestamp: endTimestamp,
      verificationReviewedBy: adminUid,
      verificationReviewedAt: now,
      verificationReviewReason: `Suspended for ${days} day(s)`,
      updatedAt: now,
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "SUSPEND_USER",
      targetUserId,
      days,
      suspensionEndTimestamp: endTimestamp,
      details: `Suspended user ${targetUserId} for ${days} day(s)`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, targetUserId, days, suspensionEndTimestamp: endTimestamp, action: "SUSPEND_USER" };
});
exports.suspendUser = exports.adminSuspendUser;

/**
 * 4. Callable: Delete User (`adminDeleteUser` / `deleteUserByAdmin`)
 */
exports.adminDeleteUser = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, true);

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const privRef = userRef.collection("private").doc("details");
  const usageRef = userRef.collection("usage").doc("daily");
  const now = Date.now();

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    tx.delete(privRef);
    tx.delete(usageRef);
    tx.delete(userRef);

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "DELETE_USER",
      targetUserId,
      details: `Deleted user profile ${targetUserId}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, targetUserId, action: "DELETE_USER" };
});
exports.deleteUserByAdmin = exports.adminDeleteUser;

/**
 * 5. Callable: Verify / Unverify User (`adminVerifyUser` / `verifyUserByAdmin`)
 * When approving (`isVerified == true`), fails closed unless:
 * - `/users/{targetUserId}` has `profileCompleted === true`
 * - `/users/{targetUserId}/private/details` exists and contains a valid calendar DOB with age >= 18
 */
exports.adminVerifyUser = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const isVerified = Boolean(data?.isVerified);
  // Prevent admin from unverifying their own account (self-lockout protection)
  const targetUserId = validateAdminTargetUserId(
    data?.targetUserId || data?.userId,
    adminUid,
    !isVerified
  );

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const privRef = userRef.collection("private").doc("details");
  const now = Date.now();
  const newStatus = isVerified ? "approved" : "pending";

  await db.runTransaction(async (tx) => {
    const [userSnap, privSnap] = await Promise.all([
      tx.get(userRef),
      isVerified ? tx.get(privRef) : Promise.resolve(null),
    ]);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    const userData = userSnap.data() || {};
    let verifiedBackendAge = null;

    if (isVerified) {
      if (userData.profileCompleted !== true) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot verify user: profileCompleted must be true."
        );
      }

      if (!privSnap || !privSnap.exists) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot verify user: canonical private DOB record (/users/{uid}/private/details) is missing."
        );
      }

      const privData = privSnap.data() || {};
      const rawDob = privData.birthDate || privData.birthday || privData.dateOfBirth;
      if (rawDob === undefined || rawDob === null || String(rawDob).trim().length === 0) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot verify user: birthDate is missing from private details."
        );
      }

      const ageResult = calculateAgeFromDob(rawDob, new Date(now));
      if (!ageResult.valid || !ageResult.isAdult) {
        throw new functions.https.HttpsError(
          "failed-precondition",
          "Cannot verify user: private DOB indicates user is under 18, in the future, or invalid calendar date."
        );
      }
      verifiedBackendAge = ageResult.age;
    }

    const updatePayload = {
      isVerified,
      verificationStatus: newStatus,
      verificationReviewedBy: adminUid,
      verificationReviewedAt: now,
      updatedAt: now,
    };

    if (verifiedBackendAge !== null) {
      updatePayload.age = verifiedBackendAge;
      updatePayload.isBanned = false;
      updatePayload.isSuspended = false;
    }

    tx.update(userRef, updatePayload);

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: isVerified ? "VERIFY_USER" : "UNVERIFY_USER",
      targetUserId,
      isVerified,
      newStatus,
      details: `${isVerified ? "Verified" : "Unverified"} user ${targetUserId}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, targetUserId, isVerified, status: newStatus };
});
exports.verifyUserByAdmin = exports.adminVerifyUser;

/**
 * 6. Callable: Grant or Revoke VIP (`adminGrantVip` / `grantVipByAdmin`)
 * Consistently updates `isPremium`, `premiumStatus`, `premiumType`, AND
 * `/users/{targetUserId}/private/details.premiumExpiryDate` inside a single Firestore transaction,
 * keeping only keys permitted by `isAllowedPrivateUserKeys` in `firestore.rules`.
 */
exports.adminGrantVip = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const isVip = Boolean(data?.isVip);
  const targetUserId = validateAdminTargetUserId(
    data?.targetUserId || data?.userId,
    adminUid,
    !isVip
  );
  const rawDurationDays = data?.durationDays !== undefined ? Number(data.durationDays) : 30;
  const durationDays =
    Number.isFinite(rawDurationDays) && rawDurationDays > 0 && rawDurationDays <= 3650
      ? Math.floor(rawDurationDays)
      : 30;

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const privRef = userRef.collection("private").doc("details");
  const now = Date.now();
  const premiumExpiryDate = isVip ? now + durationDays * 24 * 60 * 60 * 1000 : 0;

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    tx.update(userRef, {
      isPremium: isVip,
      premiumStatus: isVip,
      premiumType: isVip ? "VIP_ADMIN" : "",
      updatedAt: now,
    });

    tx.set(
      privRef,
      {
        userId: targetUserId,
        premiumExpiryDate,
        updatedAt: now,
      },
      { merge: true }
    );

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: isVip ? "GRANT_VIP" : "REVOKE_VIP",
      targetUserId,
      isVip,
      premiumExpiryDate,
      details: `${isVip ? "Granted" : "Revoked"} VIP status for user ${targetUserId} (expiry: ${premiumExpiryDate})`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return {
    success: true,
    targetUserId,
    isPremium: isVip,
    premiumStatus: isVip,
    premiumType: isVip ? "VIP_ADMIN" : "",
    premiumExpiryDate,
  };
});
exports.grantVipByAdmin = exports.adminGrantVip;

/**
 * 7. Callable: Reset User Photo (`adminResetUserPhoto` / `resetUserPhotoByAdmin`)
 */
exports.adminResetUserPhoto = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, false);

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const now = Date.now();

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    tx.update(userRef, {
      photoUrl: "",
      profileImage: "",
      photoURL: "",
      photoUrls: [],
      profilePhotos: [],
      images: [],
      updatedAt: now,
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "RESET_PHOTO",
      targetUserId,
      details: `Reset profile photos for user ${targetUserId}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, targetUserId, action: "RESET_PHOTO" };
});
exports.resetUserPhotoByAdmin = exports.adminResetUserPhoto;

/**
 * 8. Callable: Reset User Bio (`adminResetUserBio` / `resetUserBioByAdmin`)
 */
exports.adminResetUserBio = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, false);

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const now = Date.now();

  await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }

    tx.update(userRef, {
      bio: "",
      aboutMe: "",
      updatedAt: now,
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "RESET_BIO",
      targetUserId,
      details: `Cleared bio for user ${targetUserId}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, targetUserId, action: "RESET_BIO" };
});
exports.resetUserBioByAdmin = exports.adminResetUserBio;

/**
 * 9. Callable: Toggle Photo Blur (`adminTogglePhotoBlur` / `togglePhotoBlurByAdmin`)
 */
exports.adminTogglePhotoBlur = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const targetUserId = validateAdminTargetUserId(data?.targetUserId || data?.userId, adminUid, false);
  const explicitBlurred = typeof data?.isBlurred === "boolean" ? data.isBlurred : null;

  const db = admin.firestore();
  const userRef = db.collection("users").doc(targetUserId);
  const now = Date.now();

  const finalBlurred = await db.runTransaction(async (tx) => {
    const userSnap = await tx.get(userRef);
    if (!userSnap.exists) {
      throw new functions.https.HttpsError("not-found", "Target user not found.");
    }
    const u = userSnap.data() || {};
    const nextBlurred = explicitBlurred !== null ? explicitBlurred : !Boolean(u.isPhotoBlurred);

    tx.update(userRef, {
      isPhotoBlurred: nextBlurred,
      photoModerationStatus: nextBlurred ? "blurred" : "approved",
      photoModeratedAt: now,
      updatedAt: now,
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "TOGGLE_PHOTO_BLUR",
      targetUserId,
      isPhotoBlurred: nextBlurred,
      details: `Set isPhotoBlurred=${nextBlurred} for user ${targetUserId}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });

    return nextBlurred;
  });

  return { success: true, targetUserId, isPhotoBlurred: finalBlurred, action: "TOGGLE_PHOTO_BLUR" };
});
exports.togglePhotoBlurByAdmin = exports.adminTogglePhotoBlur;

/**
 * 10. Callable: Send Broadcast Notification (`adminSendBroadcast` / `sendBroadcastNotification`)
 */
exports.adminSendBroadcast = functions.https.onCall(async (data, context) => {
  const adminUid = assertCallerIsAdmin(context);
  const title = typeof data?.title === "string" ? data.title.trim() : "";
  const message = typeof data?.message === "string" ? data.message.trim() : "";

  if (!title || title.length > 150) {
    throw new functions.https.HttpsError("invalid-argument", "Valid broadcast title (1-150 chars) is required.");
  }
  if (!message || message.length > 2000) {
    throw new functions.https.HttpsError("invalid-argument", "Valid broadcast message (1-2000 chars) is required.");
  }

  const db = admin.firestore();
  const now = Date.now();
  const broadcastId = `broadcast_${now}`;
  const broadcastRef = db.collection("broadcasts").doc(broadcastId);

  await db.runTransaction(async (tx) => {
    tx.set(broadcastRef, {
      id: broadcastId,
      title,
      message,
      sentBy: adminUid,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });

    const logRef = db.collection("admin_logs").doc();
    tx.set(logRef, {
      logId: logRef.id,
      adminId: adminUid,
      action: "SEND_BROADCAST",
      targetUserId: "ALL",
      broadcastId,
      details: `Sent broadcast '${title}': ${message}`,
      timestamp: now,
      serverTimestamp: admin.firestore.FieldValue.serverTimestamp(),
    });
  });

  return { success: true, broadcastId, title, action: "SEND_BROADCAST" };
});
exports.sendBroadcastNotification = exports.adminSendBroadcast;

/**
 * Firestore Trigger on users/{userId}/private/details:
 * Calculates age from private DOB on the trusted backend, rejects under-18 accounts,
 * and overwrites any spoofed client age on the public /users/{userId} document.
 */
exports.enforceUserAgeAndPrivacy = functions.firestore
  .document("users/{userId}/private/details")
  .onWrite(async (change, context) => {
    const userId = context.params.userId;
    if (!change.after.exists) return null;

    const privData = change.after.data() || {};
    const rawDob = privData.birthDate || privData.birthday || privData.dateOfBirth;
    if (!rawDob) return null;

    const ageCheck = calculateAgeFromDob(rawDob);
    const userRef = admin.firestore().collection("users").doc(userId);
    const now = Date.now();

    if (!ageCheck.valid || !ageCheck.isAdult) {
      await userRef.set(
        {
          verificationStatus: "rejected",
          isVerified: false,
          isSuspended: true,
          onboardingCompleted: false,
          profileCompleted: false,
          isProfileComplete: false,
          verificationReviewReason: "Automated age enforcement: under-18 or invalid DOB rejected.",
          updatedAt: now,
        },
        { merge: true }
      );
      return { rejectedUnderage: true, userId };
    }

    const userSnap = await userRef.get();
    if (userSnap.exists) {
      const pubData = userSnap.data() || {};
      if (pubData.age !== ageCheck.age) {
        await userRef.update({
          age: ageCheck.age,
          updatedAt: now,
        });
      }
    }

    return { rejectedUnderage: false, age: ageCheck.age, userId };
  });

exports._securityHelpers = {
  EXPECTED_PACKAGE_NAME,
  PRODUCT_ID_TO_SUBSCRIPTION_TYPE,
  PRIMARY_REWARDED_AD_UNIT_ID,
  FALLBACK_REWARDED_INTERSTITIAL_AD_UNIT_ID,
  ALLOWED_ADMOB_REWARDED_AD_UNITS,
  SERVER_REWARD_CATALOG,
  MAX_FREE_DAILY_SWIPES,
  MAX_FREE_DAILY_MESSAGES,
  MAX_DAILY_REWARD_CLAIMS,
  REWARD_COOLDOWN_MS,
  REWARD_SESSION_TTL_MS,
  SSV_CALLBACK_DELIVERY_GRACE_MS,
  ADMOB_VERIFIER_KEYS_URL,
  PLAY_BILLING_RUNTIME_SERVICE_ACCOUNT,
  ADMOB_SSV_KEY_SERVER_SECRET,
  isLeapYear,
  isValidCalendarDate,
  calculateAgeFromDob,
  isUserApproved,
  isUserAccountActive,
  isUserApprovedOrAdmin,
  hasActivePremiumEntitlement,
  hasValidCanonicalParticipants,
  isPairBlockedInFirestore,
  checkNotificationRateLimit,
  assertCallerIsAdmin,
  parseAdMobSsvRequest,
  verifyAdMobEcdsaSignature,
  processAdMobSsvCallbackRequest,
  _setAdMobPublicKeyFetcherForTesting,
  _setGooglePlayVerifierForTesting,
  _setGooglePlayAuthClientForTesting,
  defaultGooglePlayPurchaseVerifier,
  getGooglePlayAuthClient,
  ALLOWED_REPORT_ACTIONS,
  ALLOWED_CLIENT_NOTIFICATION_TYPES,
  PRIMARY_ADMIN_EMAIL,
};
