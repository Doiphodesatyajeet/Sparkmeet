/**
 * Secure Chat Message Creation Handler for Cloudflare Workers
 * Atomic message quota enforcement and direct Firestore creation.
 */

import {
  getDocument,
  beginTransaction,
  commitWrites,
  buildSetWrite,
  sendFcmNotification,
} from "./firestore.js";
import { enforceDistributedRateLimit } from "./rateLimiter.js";
import { hasActivePremiumEntitlement } from "./premiumEntitlement.js";

const FREE_DAILY_MESSAGE_LIMIT = 20;

function canonicalPairId(uidA, uidB) {
  return uidA < uidB ? `${uidA}_${uidB}` : `${uidB}_${uidA}`;
}

function isValidHttpsUrl(url) {
  if (typeof url !== "string") return false;
  const trimmed = url.trim();
  if (trimmed.length === 0) return true;
  if (trimmed.length > 2048) return false;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === "https:";
  } catch {
    return false;
  }
}

export async function handleSendChatMessageSecure(env, authUser, body) {
  const callerUid = authUser.uid;
  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  const text = typeof body?.text === "string" ? body.text.trim() : "";
  const type = typeof body?.type === "string" ? body.type.trim().toUpperCase() : "TEXT";
  const mediaUrl = typeof body?.mediaUrl === "string" ? body.mediaUrl.trim() : "";
  const voiceDurationSec = typeof body?.voiceDurationSec === "number" ? body.voiceDurationSec : 0;

  if (!targetUserId || targetUserId === callerUid) {
    throw new Error("Invalid target user ID.");
  }

  await enforceDistributedRateLimit(env, "chat", callerUid, 30, 60000);

  if (!["TEXT", "IMAGE", "VOICE"].includes(type)) {
    throw new Error(`Invalid message type '${type}'.`);
  }

  if (type === "TEXT" && !text) {
    throw new Error("Message text is required.");
  }

  if (type === "IMAGE" && !mediaUrl) {
    throw new Error("Media URL is required for image messages.");
  }

  if (type === "VOICE") {
    if (typeof voiceDurationSec !== "number" || !Number.isFinite(voiceDurationSec) || voiceDurationSec <= 0 || voiceDurationSec > 120) {
      throw new Error("Voice message duration must be a finite number between 1 and 120 seconds.");
    }
    if (!mediaUrl) {
      throw new Error("Media URL is required for voice messages.");
    }
  } else {
    if (voiceDurationSec !== 0 && (typeof voiceDurationSec !== "number" || !Number.isFinite(voiceDurationSec) || voiceDurationSec < 0 || voiceDurationSec > 120)) {
      throw new Error("Invalid voice duration.");
    }
  }

  if (!text && !mediaUrl) {
    throw new Error("Message text or mediaUrl is required.");
  }

  if (text.length > 5000) {
    throw new Error("Message exceeds 5,000 character limit.");
  }

  if (mediaUrl && !isValidHttpsUrl(mediaUrl)) {
    throw new Error("Invalid or insecure media URL.");
  }

  const convId = canonicalPairId(callerUid, targetUserId);
  const tx = await beginTransaction(env);

  // 1. Validate caller status
  const callerUserDoc = await getDocument(env, `users/${callerUid}`, tx);
  if (!callerUserDoc?.data) {
    throw new Error("Caller profile not found.");
  }
  const callerData = callerUserDoc.data;
  if (callerData.isBanned || callerData.isSuspended) {
    throw new Error("Account is banned or suspended.");
  }

  // 2. Validate target status
  const targetUserDoc = await getDocument(env, `users/${targetUserId}`, tx);
  if (!targetUserDoc?.data) {
    throw new Error("Target user profile not found.");
  }

  // 3. Block validation
  const blockDocA = await getDocument(env, `users/${callerUid}/hiddenUsers/${targetUserId}`, tx);
  const blockDocB = await getDocument(env, `users/${targetUserId}/hiddenUsers/${callerUid}`, tx);
  if (blockDocA || blockDocB) {
    throw new Error("Cannot message a blocked user.");
  }

  // 4. Server-side active match / connection authorization check
  const matchDoc = await getDocument(env, `matches/${convId}`, tx);
  const connDoc = await getDocument(env, `connections/${convId}`, tx);
  if (!matchDoc?.data && !connDoc?.data) {
    throw new Error("Cannot message without an active match or connection.");
  }

  // 5. Message quota check
  const callerUsageDoc = await getDocument(env, `users/${callerUid}/usage/current`, tx);
  const usageData = callerUsageDoc?.data || {};

  const now = Date.now();
  const lastResetTs = usageData.lastResetTimestamp || 0;
  const isDifferentDay = Math.floor(now / 86400000) !== Math.floor(lastResetTs / 86400000);

  let dailyMessages = isDifferentDay ? 0 : (usageData.dailyMessagesSentCount || 0);
  let bonusMessages = usageData.bonusMessagesCount || 0;
  const isPremium = await hasActivePremiumEntitlement(env, callerUid, callerData, tx, now);

  if (!isPremium) {
    if (bonusMessages > 0) {
      bonusMessages -= 1;
    } else if (dailyMessages < FREE_DAILY_MESSAGE_LIMIT) {
      dailyMessages += 1;
    } else {
      throw new Error("Daily message limit reached. Upgrade to Premium or watch a rewarded video.");
    }
  }

  const messageId = `msg_${now}_${Math.random().toString(36).slice(2, 9)}`;

  const messageDoc = {
    messageId,
    id: messageId,
    conversationId: convId,
    senderId: callerUid,
    receiverId: targetUserId,
    fromUid: callerUid,
    toUid: targetUserId,
    text,
    messageText: text,
    type,
    mediaUrl: mediaUrl || null,
    voiceDurationSec: voiceDurationSec || 0,
    status: "SENT",
    isDelivered: false,
    isRead: false,
    seen: false,
    isSeen: false,
    serverVerified: true,
    createdAt: now,
    timestamp: now,
  };

  const displaySnippet = type === "IMAGE" ? "📷 Shared a photo" : type === "VOICE" ? "🎙️ Voice note" : text;

  const writes = [
    // Update usage
    buildSetWrite(env, `users/${callerUid}/usage/current`, {
      dailyMessagesSentCount: dailyMessages,
      bonusMessagesCount: bonusMessages,
      lastResetTimestamp: isDifferentDay ? now : lastResetTs,
      updatedAt: now,
    }, true),
    // Create message in subcollection
    buildSetWrite(env, `conversations/${convId}/messages/${messageId}`, messageDoc),
    // Update conversation summary
    buildSetWrite(env, `conversations/${convId}`, {
      conversationId: convId,
      participantIds: [callerUid, targetUserId],
      lastMessageText: displaySnippet,
      lastMessageTimestamp: now,
      lastSenderId: callerUid,
      updatedAt: now,
    }, true),
  ];

  await commitWrites(env, writes, tx);

  // Send FCM notification
  const targetFcmToken = targetUserDoc.data.fcmToken || "";
  if (targetFcmToken) {
    sendFcmNotification(env, {
      token: targetFcmToken,
      title: callerData.name || "New Message",
      body: displaySnippet,
      data: {
        type: "CHAT_MESSAGE",
        conversationId: convId,
        senderId: callerUid,
      },
    }).catch(() => {});
  }

  return {
    success: true,
    messageId,
    conversationId: convId,
    dailyMessagesSentCount: dailyMessages,
    bonusMessagesCount: bonusMessages,
  };
}
