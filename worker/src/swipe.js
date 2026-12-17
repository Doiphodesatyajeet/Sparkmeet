/**
 * Swipe, Like, SuperLike, and Mutual Match Handler for Cloudflare Workers
 * Executes atomic quota checks and Firestore updates with zero-trust security.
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

const FREE_DAILY_SWIPE_LIMIT = 50;

function canonicalPairId(uidA, uidB) {
  return uidA < uidB ? `${uidA}_${uidB}` : `${uidB}_${uidA}`;
}

export async function handlePerformSwipeAction(env, authUser, body) {
  const callerUid = authUser.uid;
  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  const action = typeof body?.action === "string" ? body.action.trim().toUpperCase() : "LIKE";
  const isSuperLike = Boolean(body?.isSuperLike || action === "SUPER_LIKE");

  if (!targetUserId || targetUserId === callerUid) {
    throw new Error("Invalid target user ID.");
  }

  if (!["LIKE", "PASS", "SUPER_LIKE"].includes(action)) {
    throw new Error(`Invalid swipe action '${action}'.`);
  }

  await enforceDistributedRateLimit(env, "swipe", callerUid, 60, 60000);

  // 1. Begin Firestore transaction
  const tx = await beginTransaction(env);

  // 2. Read caller profile & usage
  const callerUserDoc = await getDocument(env, `users/${callerUid}`, tx);
  if (!callerUserDoc?.data) {
    throw new Error("Caller profile not found.");
  }
  const callerData = callerUserDoc.data;
  if (callerData.isBanned || callerData.isSuspended) {
    throw new Error("Account is banned or suspended.");
  }

  const callerUsageDoc = await getDocument(env, `users/${callerUid}/usage/current`, tx);
  const usageData = callerUsageDoc?.data || {};

  const now = Date.now();
  const lastResetTs = usageData.lastResetTimestamp || 0;
  const isDifferentDay = Math.floor(now / 86400000) !== Math.floor(lastResetTs / 86400000);

  let dailySwipes = isDifferentDay ? 0 : (usageData.dailySwipesCount || 0);
  let dailyLikes = isDifferentDay ? 0 : (usageData.dailyLikesCount || 0);
  let bonusSwipes = usageData.bonusSwipesCount || 0;
  const isPremium = await hasActivePremiumEntitlement(env, callerUid, callerData, tx, now);
  const isBoostActive = Boolean(callerData.boostEndTime && callerData.boostEndTime > now);

  // 3. Enforce swipe quota for non-premium users
  if (!isPremium && !isBoostActive) {
    if (bonusSwipes > 0) {
      bonusSwipes -= 1;
    } else if (dailySwipes < FREE_DAILY_SWIPE_LIMIT) {
      dailySwipes += 1;
    } else {
      throw new Error("Daily swipe limit reached. Upgrade to Premium or watch a rewarded video for bonus swipes.");
    }
  }

  if (action === "LIKE" || action === "SUPER_LIKE") {
    dailyLikes += 1;
  }

  // 4. Read target user to ensure valid recipient and check hidden/blocked
  const targetUserDoc = await getDocument(env, `users/${targetUserId}`, tx);
  if (!targetUserDoc?.data) {
    throw new Error("Target user profile not found.");
  }

  const blockDocA = await getDocument(env, `users/${callerUid}/hiddenUsers/${targetUserId}`, tx);
  const blockDocB = await getDocument(env, `users/${targetUserId}/hiddenUsers/${callerUid}`, tx);
  if (blockDocA || blockDocB) {
    throw new Error("Interaction blocked between users.");
  }

  const writes = [];

  // Update caller usage document with independent swipe and like counters
  const updatedUsage = {
    dailySwipesCount: dailySwipes,
    dailyLikesCount: dailyLikes,
    bonusSwipesCount: bonusSwipes,
    lastResetTimestamp: isDifferentDay ? now : lastResetTs,
    updatedAt: now,
  };
  writes.push(buildSetWrite(env, `users/${callerUid}/usage/current`, updatedUsage, true));

  // Write swipe tracking document
  writes.push(
    buildSetWrite(env, `users/${callerUid}/swipes/${targetUserId}`, {
      targetUserId,
      action,
      isSuperLike,
      timestamp: now,
    })
  );

  let isMutual = false;
  let matchId = "";
  let fcmTargetToken = targetUserDoc.data.fcmToken || "";

  if (action === "PASS") {
    writes.push(
      buildSetWrite(env, `users/${callerUid}/passes/${targetUserId}`, {
        targetUserId,
        timestamp: now,
      })
    );
  } else {
    // Action is LIKE or SUPER_LIKE
    const likeDocId = `${callerUid}_${targetUserId}`;
    writes.push(
      buildSetWrite(env, `likes/${likeDocId}`, {
        likeId: likeDocId,
        senderId: callerUid,
        receiverId: targetUserId,
        likerId: callerUid,
        targetId: targetUserId,
        isSuperLike,
        createdAt: now,
        timestamp: now,
      })
    );

    // Check for reciprocal like
    const reciprocalLikeDocId = `${targetUserId}_${callerUid}`;
    const reciprocalLike = await getDocument(env, `likes/${reciprocalLikeDocId}`, tx);

    if (reciprocalLike?.data) {
      isMutual = true;
      matchId = canonicalPairId(callerUid, targetUserId);

      // Preserve original matchedAt timestamp if match document already exists
      const existingMatchDoc = await getDocument(env, `matches/${matchId}`, tx);
      const existingMatchData = existingMatchDoc?.data || {};
      const originalMatchedAt = existingMatchData.matchedAt || existingMatchData.createdAt || now;
      const originalCreatedAt = existingMatchData.createdAt || originalMatchedAt;

      // Create match document
      writes.push(
        buildSetWrite(env, `matches/${matchId}`, {
          matchId,
          participantIds: [callerUid, targetUserId],
          matchedAt: originalMatchedAt,
          createdAt: originalCreatedAt,
          status: "ACTIVE",
        }, true)
      );

      const existingConvDoc = await getDocument(env, `conversations/${matchId}`, tx);
      const existingConvData = existingConvDoc?.data || {};
      const convCreatedAt = existingConvData.createdAt || now;

      // Create conversation document
      writes.push(
        buildSetWrite(env, `conversations/${matchId}`, {
          conversationId: matchId,
          participantIds: [callerUid, targetUserId],
          createdAt: convCreatedAt,
          lastMessageText: existingConvData.lastMessageText || "You matched! Say hi 👋",
          lastMessageTimestamp: existingConvData.lastMessageTimestamp || now,
        }, true)
      );
    }
  }

  // 5. Commit atomic transaction
  await commitWrites(env, writes, tx);

  // 6. Asynchronous FCM push notification dispatch
  if (fcmTargetToken) {
    if (isMutual) {
      sendFcmNotification(env, {
        token: fcmTargetToken,
        title: "It's a Match! 🎉",
        body: `You matched with ${callerData.name || "someone"}! Say hi 👋`,
        data: { type: "MATCH", matchId },
      }).catch(() => {});
    } else if (action !== "PASS") {
      sendFcmNotification(env, {
        token: fcmTargetToken,
        title: isSuperLike ? "Super Like! 🌟" : "New Like! ✨",
        body: `${callerData.name || "Someone"} liked your profile!`,
        data: { type: "LIKE" },
      }).catch(() => {});
    }
  }

  return {
    success: true,
    isMutual,
    matchId,
    dailySwipesCount: dailySwipes,
    dailyLikesCount: dailyLikes,
    bonusSwipesCount: bonusSwipes,
  };
}
