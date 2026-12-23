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

  // 5. Verified active Premium & atomic message quota check
  const now = Date.now();
  const entitlement = await resolveVerifiedPremiumState(env, callerUid, callerData, tx, now);
  const callerUsageDoc = await getDocument(env, `users/${callerUid}/usage/current`, tx);
  const effectiveUsage = computeEffectiveUsage(callerUsageDoc?.data || {}, now);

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

  const messageId = `msg_${now}_${Math.random().toString(36).slice(2, 9)}`;
  const notifId = `msgnotif_${now}_${Math.random().toString(36).slice(2, 9)}`;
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

  // Send FCM notification
  const targetFcmToken = targetUserDoc.data.fcmToken || "";
  if (targetFcmToken) {
    sendFcmNotification(env, {
      token: targetFcmToken,
      title: senderDisplayName,
      body: displaySnippet,
      data: {
        type: "MESSAGE",
        conversationId: convId,
        senderId: callerUid,
      },
    }).catch(() => {});
  }

  return {
    success: true,
    messageId,
    conversationId: convId,
    isPremium: entitlement.isPremium,
    dailyMessagesLimit: FREE_DAILY_MESSAGE_LIMIT,
    dailyMessagesSentCount: dailyMessages,
    bonusMessagesCount: bonusMessages,
    remainingMessages,
  };
}
