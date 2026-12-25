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
import {
  FREE_DAILY_MESSAGE_LIMIT,
  computeEffectiveUsage,
  resolveVerifiedPremiumState,
} from "./entitlement.js";

const MAX_CHAT_TX_ATTEMPTS = 4;
const CLIENT_MESSAGE_ID_PATTERN = /^[A-Za-z0-9_-]{8,80}$/;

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

function buildDeterministicMessageId(callerUid, clientMessageId) {
  const safeUid = String(callerUid).replace(/[^A-Za-z0-9_-]/g, "_").slice(0, 64);
  return `cm_${safeUid}_${clientMessageId}`;
}

async function executeChatTransactionAttempt(env, {
  callerUid,
  targetUserId,
  text,
  type,
  mediaUrl,
  convId,
  cleanClientMessageId,
}) {
  const tx = await beginTransaction(env);
  const deterministicMsgId = cleanClientMessageId
    ? buildDeterministicMessageId(callerUid, cleanClientMessageId)
    : null;

  // 1. Validate caller, target, blocks, active match/connection, and optional idempotent message inside tx
  const [
    callerUserDoc,
    targetUserDoc,
    hiddenDocA,
    hiddenDocB,
    blockDocA,
    blockDocB,
    matchDoc,
    connDoc,
    existingIdempotentDoc,
  ] = await Promise.all([
    getDocument(env, `users/${callerUid}`, tx),
    getDocument(env, `users/${targetUserId}`, tx),
    getDocument(env, `users/${callerUid}/hiddenUsers/${targetUserId}`, tx),
    getDocument(env, `users/${targetUserId}/hiddenUsers/${callerUid}`, tx),
    getDocument(env, `blocks/${callerUid}_${targetUserId}`, tx),
    getDocument(env, `blocks/${targetUserId}_${callerUid}`, tx),
    getDocument(env, `matches/${convId}`, tx),
    getDocument(env, `connections/${convId}`, tx),
    deterministicMsgId
      ? getDocument(env, `conversations/${convId}/messages/${deterministicMsgId}`, tx)
      : Promise.resolve(null),
  ]);

  if (!callerUserDoc?.data) {
    throw new Error("Caller profile not found.");
  }
  const callerData = callerUserDoc.data;
  if (callerData.isBanned || callerData.isSuspended) {
    throw new Error("Account is banned or suspended.");
  }

  if (!targetUserDoc?.data) {
    throw new Error("Target user profile not found.");
  }
  if (targetUserDoc.data.isBanned || targetUserDoc.data.isSuspended) {
    throw new Error("Target user account is unavailable.");
  }

  if (hiddenDocA || hiddenDocB || blockDocA || blockDocB) {
    throw new Error("Cannot message a blocked user.");
  }

  if (!matchDoc?.data && !connDoc?.data) {
    throw new Error("Cannot message without an active match or connection.");
  }

  const now = Date.now();
  const entitlement = await resolveVerifiedPremiumState(env, callerUid, callerData, tx, now);
  const callerUsageDoc = await getDocument(env, `users/${callerUid}/usage/current`, tx);
  const effectiveUsage = computeEffectiveUsage(callerUsageDoc?.data || {}, now);

  // Idempotent duplicate check: never deduct quota, increment unreadCounts, create notifications, or send FCM again.
  if (deterministicMsgId && existingIdempotentDoc?.data) {
    if (existingIdempotentDoc.data.senderId && existingIdempotentDoc.data.senderId !== callerUid) {
      throw new Error("Message identifier belongs to another sender.");
    }
    const currentRemainingMessages = entitlement.isPremium
      ? -1
      : Math.max(0, FREE_DAILY_MESSAGE_LIMIT - effectiveUsage.dailyMessagesSentCount) +
        effectiveUsage.bonusMessagesCount;
    return {
      response: {
        success: true,
        duplicate: true,
        messageId: deterministicMsgId,
        conversationId: convId,
        isPremium: entitlement.isPremium,
        dailyMessagesLimit: FREE_DAILY_MESSAGE_LIMIT,
        dailyMessagesSentCount: effectiveUsage.dailyMessagesSentCount,
        bonusMessagesCount: effectiveUsage.bonusMessagesCount,
        remainingMessages: currentRemainingMessages,
      },
      fcmPayload: null,
    };
  }

  let dailyMessages = effectiveUsage.dailyMessagesSentCount;
  let bonusMessages = effectiveUsage.bonusMessagesCount;

  if (!entitlement.isPremium) {
    if (bonusMessages > 0) {
      bonusMessages -= 1;
    } else if (dailyMessages < FREE_DAILY_MESSAGE_LIMIT) {
      dailyMessages += 1;
    } else {
      const quotaErr = new Error("Daily message limit reached. Upgrade to Premium or watch a rewarded video.");
      quotaErr.statusCode = 400;
      quotaErr.code = "CHAT_QUOTA_EXCEEDED";
      quotaErr.details = {
        quotaType: "MESSAGES",
        dailyLimit: FREE_DAILY_MESSAGE_LIMIT,
        dailyUsed: dailyMessages,
        bonusRemaining: bonusMessages,
        remainingMessages: 0,
      };
      throw quotaErr;
    }
  }

  const remainingMessages = entitlement.isPremium
    ? -1
    : Math.max(0, FREE_DAILY_MESSAGE_LIMIT - dailyMessages) + bonusMessages;

  // Read existing conversation to preserve/increment unreadCounts accurately
  const existingConvDoc = await getDocument(env, `conversations/${convId}`, tx);
  const existingConvData = existingConvDoc?.data || {};
  const existingUnread =
    existingConvData.unreadCounts && typeof existingConvData.unreadCounts === "object"
      ? existingConvData.unreadCounts
      : {};
  const sortedParticipants =
    callerUid < targetUserId ? [callerUid, targetUserId] : [targetUserId, callerUid];
  const updatedUnreadCounts = {
    ...existingUnread,
    [callerUid]: typeof existingUnread[callerUid] === "number" ? existingUnread[callerUid] : 0,
    [targetUserId]:
      (typeof existingUnread[targetUserId] === "number" ? existingUnread[targetUserId] : 0) + 1,
  };

  const messageId =
    deterministicMsgId || `msg_${now}_${Math.random().toString(36).slice(2, 9)}`;
  const notifId = deterministicMsgId
    ? `msgnotif_${deterministicMsgId}`
    : `msgnotif_${now}_${Math.random().toString(36).slice(2, 9)}`;
  const displaySnippet = type === "IMAGE" ? "Sent a photo" : text;
  const senderDisplayName =
    (typeof callerData.name === "string" && callerData.name.trim()) ||
    (typeof callerData.firstName === "string" && callerData.firstName.trim()) ||
    (typeof callerData.username === "string" && callerData.username.trim()) ||
    "Someone";
  const senderPhotoUrl =
    (typeof callerData.photoUrl === "string" && callerData.photoUrl.trim()) ||
    (typeof callerData.profileImage === "string" && callerData.profileImage.trim()) ||
    "";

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
    mediaUrl: mediaUrl || "",
    status: "SENT",
    isDelivered: true,
    isRead: false,
    seen: false,
    isSeen: false,
    isUnsent: false,
    deletedForUsers: [],
    serverVerified: true,
    createdAt: now,
    timestamp: now,
  };
  if (cleanClientMessageId) {
    messageDoc.clientMessageId = cleanClientMessageId;
  }

  const conversationWrite = {
    conversationId: convId,
    participantIds: sortedParticipants,
    participants: sortedParticipants,
    user1Id: sortedParticipants[0],
    user2Id: sortedParticipants[1],
    lastMessage: displaySnippet,
    lastMessageText: displaySnippet,
    lastMessageTime: now,
    lastMessageTimestamp: now,
    lastSenderId: callerUid,
    unreadCounts: updatedUnreadCounts,
    updatedAt: now,
  };
  if (!existingConvData.createdAt) {
    conversationWrite.createdAt = now;
  }

  const notificationDoc = {
    notificationId: notifId,
    userId: targetUserId,
    actorId: callerUid,
    actorName: senderDisplayName,
    actorPhotoUrl: senderPhotoUrl,
    type: "MESSAGE",
    title: "New message",
    body: `${senderDisplayName}: ${displaySnippet.slice(0, 80)}`,
    targetId: callerUid,
    isRead: false,
    createdAt: now,
  };

  const writes = [
    // Update usage
    buildSetWrite(env, `users/${callerUid}/usage/current`, {
      dailyMessagesSentCount: dailyMessages,
      bonusMessagesCount: bonusMessages,
      lastResetTimestamp: effectiveUsage.lastResetTimestamp,
      updatedAt: now,
    }, true),
    // Create message in subcollection
    buildSetWrite(env, `conversations/${convId}/messages/${messageId}`, messageDoc),
    // Update conversation summary
    buildSetWrite(env, `conversations/${convId}`, conversationWrite, true),
    // Create persistent in-app notification document matching Firestore rules allowlist
    buildSetWrite(env, `notifications/${targetUserId}/items/${notifId}`, notificationDoc),
  ];

  await commitWrites(env, writes, tx);

  const targetFcmToken = targetUserDoc.data.fcmToken || "";
  const fcmPayload = targetFcmToken
    ? {
        token: targetFcmToken,
        title: senderDisplayName,
        body: displaySnippet,
        data: {
          type: "MESSAGE",
          conversationId: convId,
          senderId: callerUid,
        },
      }
    : null;

  return {
    response: {
      success: true,
      duplicate: false,
      messageId,
      conversationId: convId,
      isPremium: entitlement.isPremium,
      dailyMessagesLimit: FREE_DAILY_MESSAGE_LIMIT,
      dailyMessagesSentCount: dailyMessages,
      bonusMessagesCount: bonusMessages,
      remainingMessages,
    },
    fcmPayload,
  };
}

export async function handleSendChatMessageSecure(env, authUser, body) {
  const callerUid = authUser.uid;
  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  const text = typeof body?.text === "string" ? body.text.trim() : "";
  const type = typeof body?.type === "string" ? body.type.trim().toUpperCase() : "TEXT";
  const mediaUrl = typeof body?.mediaUrl === "string" ? body.mediaUrl.trim() : "";
  const rawClientMessageId = body?.clientMessageId;

  let cleanClientMessageId = "";
  if (rawClientMessageId !== undefined && rawClientMessageId !== null && String(rawClientMessageId).trim() !== "") {
    cleanClientMessageId = String(rawClientMessageId).trim();
    if (!CLIENT_MESSAGE_ID_PATTERN.test(cleanClientMessageId)) {
      throw new Error("Invalid clientMessageId format.");
    }
  }

  if (!targetUserId || targetUserId === callerUid) {
    throw new Error("Invalid target user ID.");
  }

  await enforceDistributedRateLimit(env, "chat", callerUid, 30, 60000);

  if (!["TEXT", "IMAGE"].includes(type)) {
    throw new Error(`Invalid message type '${type}'. Only TEXT and IMAGE are supported.`);
  }

  if (type === "TEXT" && !text) {
    throw new Error("Message text is required.");
  }

  if (type === "IMAGE" && !mediaUrl) {
    throw new Error("Media URL is required for image messages.");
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
  let lastConflictErr = null;

  for (let attempt = 1; attempt <= MAX_CHAT_TX_ATTEMPTS; attempt++) {
    try {
      const result = await executeChatTransactionAttempt(env, {
        callerUid,
        targetUserId,
        text,
        type,
        mediaUrl,
        convId,
        cleanClientMessageId,
      });
      if (result.fcmPayload) {
        sendFcmNotification(env, result.fcmPayload).catch(() => {});
      }
      return result.response;
    } catch (err) {
      if (isRetryableTransactionConflict(err) && attempt < MAX_CHAT_TX_ATTEMPTS) {
        lastConflictErr = err;
        await new Promise((resolve) => setTimeout(resolve, 15 * attempt));
        continue;
      }
      throw err;
    }
  }

  throw lastConflictErr || new Error("Chat transaction failed due to concurrent modification.");
}
