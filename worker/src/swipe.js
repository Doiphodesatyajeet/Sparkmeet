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
import {
  FREE_DAILY_SWIPE_LIMIT,
  computeEffectiveUsage,
  resolveVerifiedPremiumState,
} from "./entitlement.js";

function canonicalPairId(uidA, uidB) {
  return uidA < uidB ? `${uidA}_${uidB}` : `${uidB}_${uidA}`;
}

const activePairLocks = new Map();

async function withPairSwipeLock(key, fn) {
  const previous = activePairLocks.get(key) || Promise.resolve();
  let releaseCurrent;
  const current = new Promise((resolve) => {
    releaseCurrent = resolve;
  });
  const chained = previous.then(() => current);
  activePairLocks.set(key, chained);
  try {
    await previous;
    return await fn();
  } finally {
    releaseCurrent();
    if (activePairLocks.get(key) === chained) {
      activePairLocks.delete(key);
    }
  }
}

function buildPublicLikerSnapshot(callerData) {
  const rawPhoto =
    (typeof callerData.photoUrl === "string" && callerData.photoUrl.trim()) ||
    (typeof callerData.profileImage === "string" && callerData.profileImage.trim()) ||
    (Array.isArray(callerData.photoUrls) && typeof callerData.photoUrls[0] === "string"
      ? callerData.photoUrls[0].trim()
      : "");
  const safePhotoUrl = /^https:\/\//i.test(rawPhoto) ? rawPhoto : "";
  const likerName = (
    (typeof callerData.name === "string" && callerData.name.trim()) ||
    (typeof callerData.displayName === "string" && callerData.displayName.trim()) ||
    (typeof callerData.firstName === "string" && callerData.firstName.trim()) ||
    (typeof callerData.username === "string" && callerData.username.trim()) ||
    "SparkMeet Member"
  ).slice(0, 80);
  const likerUsername = (
    typeof callerData.username === "string"
      ? callerData.username.trim().replace(/^@/, "")
      : ""
  ).slice(0, 40);
  const cityStr = typeof callerData.city === "string" ? callerData.city.trim() : "";
  const countryStr = typeof callerData.country === "string" ? callerData.country.trim() : "";
  const locationStr = typeof callerData.location === "string" ? callerData.location.trim() : "";
  const likerCity = (
    cityStr && countryStr ? `${cityStr}, ${countryStr}` : (cityStr || locationStr)
  ).slice(0, 60);

  return { safePhotoUrl, likerName, likerUsername, likerCity };
}

function buildTargetSnapshot(targetData) {
  const rawPhoto =
    (typeof targetData.photoUrl === "string" && targetData.photoUrl.trim()) ||
    (typeof targetData.profileImage === "string" && targetData.profileImage.trim()) ||
    (Array.isArray(targetData.photoUrls) && typeof targetData.photoUrls[0] === "string"
      ? targetData.photoUrls[0].trim()
      : "");
  const safePhotoUrl = /^https:\/\//i.test(rawPhoto) ? rawPhoto : "";
  const name = (
    (typeof targetData.name === "string" && targetData.name.trim()) ||
    (typeof targetData.displayName === "string" && targetData.displayName.trim()) ||
    (typeof targetData.firstName === "string" && targetData.firstName.trim()) ||
    (typeof targetData.username === "string" && targetData.username.trim()) ||
    "SparkMeet Member"
  ).slice(0, 80);
  return { safePhotoUrl, name };
}

const MAX_SWIPE_TX_ATTEMPTS = 4;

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

async function executeSwipeTransactionAttempt(env, callerUid, targetUserId, action) {
  const isSuperLike = action === "SUPER_LIKE";

  // 1. Begin a fresh Firestore transaction for this attempt
  const tx = await beginTransaction(env);

  // 2. Read caller profile, target profile, and all block documents BEFORE quota mutation
  const [
    callerUserDoc,
    targetUserDoc,
    hiddenA,
    hiddenB,
    blockDocA,
    blockDocB,
  ] = await Promise.all([
    getDocument(env, `users/${callerUid}`, tx),
    getDocument(env, `users/${targetUserId}`, tx),
    getDocument(env, `users/${callerUid}/hiddenUsers/${targetUserId}`, tx),
    getDocument(env, `users/${targetUserId}/hiddenUsers/${callerUid}`, tx),
    getDocument(env, `blocks/${callerUid}_${targetUserId}`, tx),
    getDocument(env, `blocks/${targetUserId}_${callerUid}`, tx),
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
  const targetData = targetUserDoc.data;
  if (targetData.isBanned || targetData.isSuspended) {
    throw new Error("Target user profile is unavailable.");
  }

  if (hiddenA?.data || hiddenB?.data || blockDocA?.data || blockDocB?.data) {
    throw new Error("Interaction blocked between users.");
  }

  const now = Date.now();
  const pairId = canonicalPairId(callerUid, targetUserId);

  // 3. Read entitlement, current usage, and existing swipe/like/request/connection state atomically
  const [
    entitlement,
    callerUsageDoc,
    sentProfileLikeDoc,
    targetProfileLikeDoc,
    existingSwipeDoc,
    connDoc,
    existingMatchDoc,
    outgoingReqDoc,
    incomingReqDoc,
    reciprocalLikeDoc,
  ] = await Promise.all([
    resolveVerifiedPremiumState(env, callerUid, callerData, tx, now),
    getDocument(env, `users/${callerUid}/usage/current`, tx),
    getDocument(env, `users/${callerUid}/sent_profile_likes/${targetUserId}`, tx),
    getDocument(env, `users/${targetUserId}/profile_likes/${callerUid}`, tx),
    getDocument(env, `users/${callerUid}/swipes/${targetUserId}`, tx),
    getDocument(env, `connections/${pairId}`, tx),
    getDocument(env, `matches/${pairId}`, tx),
    getDocument(env, `friend_requests/${callerUid}_${targetUserId}`, tx),
    getDocument(env, `friend_requests/${targetUserId}_${callerUid}`, tx),
    getDocument(env, `likes/${targetUserId}_${callerUid}`, tx),
  ]);

  const effectiveUsage = computeEffectiveUsage(callerUsageDoc?.data || {}, now);
  let dailySwipes = effectiveUsage.dailySwipesCount;
  let dailyLikes = effectiveUsage.dailyLikesCount;
  let bonusSwipes = effectiveUsage.bonusSwipesCount;

  const currentRemainingSwipes = entitlement.isPremium
    ? -1
    : Math.max(0, FREE_DAILY_SWIPE_LIMIT - dailySwipes) + bonusSwipes;

  const hasActiveLike = Boolean(sentProfileLikeDoc?.data && targetProfileLikeDoc?.data);
  const matchStatus = existingMatchDoc?.data?.status;
  const isActiveMatchDoc = Boolean(
    existingMatchDoc?.data &&
      matchStatus !== "UNMATCHED" &&
      matchStatus !== "INACTIVE" &&
      matchStatus !== "REMOVED"
  );
  const isAlreadyConnected = Boolean(connDoc?.data || isActiveMatchDoc);
  const outgoingStatus =
    typeof outgoingReqDoc?.data?.status === "string"
      ? outgoingReqDoc.data.status.trim().toLowerCase()
      : "";
  const incomingStatus =
    typeof incomingReqDoc?.data?.status === "string"
      ? incomingReqDoc.data.status.trim().toLowerCase()
      : "";
  const outgoingPending = outgoingStatus === "pending";
  const outgoingDeclined = outgoingStatus === "declined";
  const outgoingCancelled = outgoingStatus === "cancelled";
  const incomingPending = incomingStatus === "pending";

  // 4. Transactional idempotency, upgrade, & repeat deduplication BEFORE charging swipe quota
  if (action === "PASS") {
    const prevPassTs = Number(existingSwipeDoc?.data?.timestamp || 0);
    if (
      existingSwipeDoc?.data?.action === "PASS" &&
      prevPassTs > 0 &&
      now - prevPassTs < 10000
    ) {
      return {
        response: {
          success: true,
          duplicate: true,
          alreadyLiked: false,
          alreadyPending: false,
          alreadyConnected: isAlreadyConnected,
          acceptedIncoming: false,
          isMutual: isAlreadyConnected,
          matchId: isAlreadyConnected ? pairId : "",
          isPremium: entitlement.isPremium,
          dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
          dailySwipesCount: dailySwipes,
          dailyLikesCount: dailyLikes,
          bonusSwipesCount: bonusSwipes,
          remainingSwipes: currentRemainingSwipes,
        },
        fcmPayload: null,
      };
    }
  } else if (action === "LIKE") {
    if (hasActiveLike) {
      return {
        response: {
          success: true,
          duplicate: true,
          alreadyLiked: true,
          alreadyPending: outgoingPending,
          alreadyConnected: isAlreadyConnected,
          acceptedIncoming: false,
          isMutual: isAlreadyConnected,
          matchId: isAlreadyConnected ? pairId : "",
          isPremium: entitlement.isPremium,
          dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
          dailySwipesCount: dailySwipes,
          dailyLikesCount: dailyLikes,
          bonusSwipesCount: bonusSwipes,
          remainingSwipes: currentRemainingSwipes,
        },
        fcmPayload: null,
      };
    }
  } else if (action === "SUPER_LIKE") {
    if (isAlreadyConnected) {
      return {
        response: {
          success: true,
          duplicate: true,
          alreadyLiked: hasActiveLike,
          alreadyPending: false,
          alreadyConnected: true,
          acceptedIncoming: false,
          isMutual: true,
          matchId: pairId,
          isPremium: entitlement.isPremium,
          dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
          dailySwipesCount: dailySwipes,
          dailyLikesCount: dailyLikes,
          bonusSwipesCount: bonusSwipes,
          remainingSwipes: currentRemainingSwipes,
        },
        fcmPayload: null,
      };
    }
    if (outgoingPending) {
      return {
        response: {
          success: true,
          duplicate: true,
          alreadyLiked: hasActiveLike,
          alreadyPending: true,
          alreadyConnected: false,
          acceptedIncoming: false,
          isMutual: false,
          matchId: "",
          isPremium: entitlement.isPremium,
          dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
          dailySwipesCount: dailySwipes,
          dailyLikesCount: dailyLikes,
          bonusSwipesCount: bonusSwipes,
          remainingSwipes: currentRemainingSwipes,
        },
        fcmPayload: null,
      };
    }
    if (outgoingDeclined && !incomingPending) {
      return {
        response: {
          success: true,
          duplicate: true,
          alreadyLiked: hasActiveLike,
          alreadyPending: false,
          alreadyConnected: false,
          acceptedIncoming: false,
          isMutual: false,
          matchId: "",
          isPremium: entitlement.isPremium,
          dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
          dailySwipesCount: dailySwipes,
          dailyLikesCount: dailyLikes,
          bonusSwipesCount: bonusSwipes,
          remainingSwipes: currentRemainingSwipes,
        },
        fcmPayload: null,
      };
    }
    if (
      hasActiveLike &&
      existingSwipeDoc?.data?.action === "SUPER_LIKE" &&
      !outgoingCancelled &&
      !incomingPending
    ) {
      return {
        response: {
          success: true,
          duplicate: true,
          alreadyLiked: true,
          alreadyPending: false,
          alreadyConnected: false,
          acceptedIncoming: false,
          isMutual: false,
          matchId: "",
          isPremium: entitlement.isPremium,
          dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
          dailySwipesCount: dailySwipes,
          dailyLikesCount: dailyLikes,
          bonusSwipesCount: bonusSwipes,
          remainingSwipes: currentRemainingSwipes,
        },
        fcmPayload: null,
      };
    }
  }

  // Upgrading an existing active LIKE to SUPER_LIKE (or resending a cancelled Super Like while
  // the active like still exists) promotes the interaction without double-charging swipe/like quota.
  // After unlikeProfile(), hasActiveLike is false, so a subsequent LIKE/SUPER_LIKE charges 1 swipe.
  const isUpgradingExistingActiveLike = isSuperLike && hasActiveLike;

  // 5. Enforce swipe quota ONLY after confirming non-duplicate, non-blocked, non-upgrade action
  if (!entitlement.isPremium && !isUpgradingExistingActiveLike) {
    if (bonusSwipes > 0) {
      bonusSwipes -= 1;
    } else if (dailySwipes < FREE_DAILY_SWIPE_LIMIT) {
      dailySwipes += 1;
    } else {
      const quotaErr = new Error(
        "Daily swipe limit reached. Upgrade to Premium or watch a rewarded video for bonus swipes."
      );
      quotaErr.statusCode = 400;
      quotaErr.code = "SWIPE_QUOTA_EXCEEDED";
      quotaErr.details = {
        quotaType: "SWIPES",
        dailyLimit: FREE_DAILY_SWIPE_LIMIT,
        dailyUsed: dailySwipes,
        bonusRemaining: bonusSwipes,
        remainingSwipes: 0,
      };
      throw quotaErr;
    }
  }

  if ((action === "LIKE" || action === "SUPER_LIKE") && !isUpgradingExistingActiveLike) {
    dailyLikes += 1;
  }

  const remainingSwipes = entitlement.isPremium
    ? -1
    : Math.max(0, FREE_DAILY_SWIPE_LIMIT - dailySwipes) + bonusSwipes;

  const writes = [];

  if (!isUpgradingExistingActiveLike) {
    // Update caller usage document with independent swipe and like counters
    const updatedUsage = {
      dailySwipesCount: dailySwipes,
      dailyLikesCount: dailyLikes,
      bonusSwipesCount: bonusSwipes,
      lastResetTimestamp: effectiveUsage.lastResetTimestamp,
      updatedAt: now,
    };
    writes.push(buildSetWrite(env, `users/${callerUid}/usage/current`, updatedUsage, true));
  }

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
  let acceptedIncoming = false;
  let matchId = "";
  const fcmTargetToken = targetData.fcmToken || "";
  const callerSnapshot = buildPublicLikerSnapshot(callerData);
  const targetSnapshot = buildTargetSnapshot(targetData);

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

    writes.push(
      buildSetWrite(
        env,
        `users/${targetUserId}/profile_likes/${callerUid}`,
        {
          likerId: callerUid,
          targetUserId,
          likerName: callerSnapshot.likerName,
          likerUsername: callerSnapshot.likerUsername,
          likerPhotoUrl: callerSnapshot.safePhotoUrl,
          likerCity: callerSnapshot.likerCity,
          createdAt: now,
          updatedAt: now,
        },
        true
      )
    );
    writes.push(
      buildSetWrite(
        env,
        `users/${callerUid}/sent_profile_likes/${targetUserId}`,
        {
          likerId: callerUid,
          targetUserId,
          createdAt: now,
          updatedAt: now,
        },
        true
      )
    );

    const hasReciprocalLike = Boolean(reciprocalLikeDoc?.data);
    const sortedParticipants =
      callerUid < targetUserId ? [callerUid, targetUserId] : [targetUserId, callerUid];

    if (hasReciprocalLike || (isSuperLike && incomingPending)) {
      isMutual = true;
      matchId = pairId;

      const existingMatchData = existingMatchDoc?.data || {};
      const originalMatchedAt = existingMatchData.matchedAt || existingMatchData.createdAt || now;
      const originalCreatedAt = existingMatchData.createdAt || originalMatchedAt;

      writes.push(
        buildSetWrite(
          env,
          `matches/${matchId}`,
          {
            matchId,
            participantIds: sortedParticipants,
            matchedAt: originalMatchedAt,
            createdAt: originalCreatedAt,
            status: "ACTIVE",
          },
          true
        )
      );

      if (isSuperLike && incomingPending) {
        acceptedIncoming = true;
        const incomingReqId = `${targetUserId}_${callerUid}`;
        writes.push(
          buildSetWrite(
            env,
            `friend_requests/${incomingReqId}`,
            {
              status: "accepted",
              updatedAt: now,
            },
            true
          )
        );
        writes.push(
          buildSetWrite(
            env,
            `connections/${pairId}`,
            {
              connectionId: pairId,
              users: sortedParticipants,
              user1Id: sortedParticipants[0],
              user2Id: sortedParticipants[1],
              connectedAt: now,
              lastInteractionAt: now,
              source: "friend_request",
            },
            true
          )
        );

        const notifId = `notif_acc_${callerUid}_${targetUserId}`;
        writes.push(
          buildSetWrite(
            env,
            `notifications/${targetUserId}/items/${notifId}`,
            {
              notificationId: notifId,
              userId: targetUserId,
              actorId: callerUid,
              actorName: callerSnapshot.likerName,
              actorPhotoUrl: callerSnapshot.safePhotoUrl,
              type: "request_accepted",
              title: `${callerSnapshot.likerName} accepted your friend request`,
              body: "You are now friends! Say hello in Messages.",
              targetId: callerUid,
              isRead: false,
              createdAt: now,
            },
            true
          )
        );
      } else if (isSuperLike) {
        writes.push(
          buildSetWrite(
            env,
            `connections/${pairId}`,
            {
              connectionId: pairId,
              users: sortedParticipants,
              user1Id: sortedParticipants[0],
              user2Id: sortedParticipants[1],
              connectedAt: now,
              lastInteractionAt: now,
              source: "super_like_match",
            },
            true
          )
        );
      }

      const existingConvDoc = await getDocument(env, `conversations/${matchId}`, tx);
      const existingConvData = existingConvDoc?.data || {};
      const convCreatedAt = existingConvData.createdAt || now;
      const defaultMsg =
        existingConvData.lastMessage ||
        existingConvData.lastMessageText ||
        "You matched! Say hi 👋";
      const existingTime =
        existingConvData.lastMessageTime || existingConvData.lastMessageTimestamp || now;

      writes.push(
        buildSetWrite(
          env,
          `conversations/${matchId}`,
          {
            conversationId: matchId,
            participantIds: sortedParticipants,
            participants: sortedParticipants,
            user1Id: sortedParticipants[0],
            user2Id: sortedParticipants[1],
            createdAt: convCreatedAt,
            lastMessage: defaultMsg,
            lastMessageText: defaultMsg,
            lastMessageTime: existingTime,
            lastMessageTimestamp: existingTime,
            unreadCounts: existingConvData.unreadCounts || {
              [sortedParticipants[0]]: 0,
              [sortedParticipants[1]]: 0,
            },
            updatedAt: now,
          },
          true
        )
      );
    } else if (isSuperLike) {
      // Fresh outgoing Super Like (or LIKE -> SUPER_LIKE upgrade): create friend_requests + notification atomically
      const outgoingReqId = `${callerUid}_${targetUserId}`;
      writes.push(
        buildSetWrite(
          env,
          `friend_requests/${outgoingReqId}`,
          {
            requestId: outgoingReqId,
            senderId: callerUid,
            senderName: callerSnapshot.likerName,
            senderPhotoUrl: callerSnapshot.safePhotoUrl,
            senderCity: callerSnapshot.likerCity,
            receiverId: targetUserId,
            receiverName: targetSnapshot.name,
            receiverPhotoUrl: targetSnapshot.safePhotoUrl,
            status: "pending",
            note: "Super Like",
            createdAt: now,
            updatedAt: now,
          },
          true
        )
      );

      const notifId = `notif_fr_${callerUid}_${targetUserId}`;
      writes.push(
        buildSetWrite(
          env,
          `notifications/${targetUserId}/items/${notifId}`,
          {
            notificationId: notifId,
            userId: targetUserId,
            actorId: callerUid,
            actorName: callerSnapshot.likerName,
            actorPhotoUrl: callerSnapshot.safePhotoUrl,
            type: "friend_request",
            title: `${callerSnapshot.likerName} sent you a friend request`,
            body: "Super Like",
            targetId: callerUid,
            isRead: false,
            createdAt: now,
          },
          true
        )
      );
    }
  }

  // 6. Commit atomic transaction
  await commitWrites(env, writes, tx);

  let fcmPayload = null;
  if (fcmTargetToken) {
    if (isMutual) {
      fcmPayload = {
        token: fcmTargetToken,
        title: "It's a Match! 🎉",
        body: `You matched with ${callerSnapshot.likerName}! Say hi 👋`,
        data: { type: "MATCH", matchId },
      };
    } else if (action !== "PASS") {
      fcmPayload = {
        token: fcmTargetToken,
        title: isSuperLike ? "Super Like! 🌟" : "New Like! ✨",
        body: `${callerSnapshot.likerName} liked your profile!`,
        data: { type: "LIKE" },
      };
    }
  }

  return {
    response: {
      success: true,
      duplicate: false,
      alreadyLiked: isUpgradingExistingActiveLike,
      alreadyPending: false,
      alreadyConnected: false,
      acceptedIncoming,
      isMutual,
      matchId,
      isPremium: entitlement.isPremium,
      dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
      dailySwipesCount: dailySwipes,
      dailyLikesCount: dailyLikes,
      bonusSwipesCount: bonusSwipes,
      remainingSwipes,
    },
    fcmPayload,
  };
}

export async function handlePerformSwipeAction(env, authUser, body) {
  const callerUid = authUser.uid;
  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  const action = typeof body?.action === "string" ? body.action.trim().toUpperCase() : "LIKE";

  if (!targetUserId || targetUserId === callerUid) {
    throw new Error("Invalid target user ID.");
  }

  if (!["LIKE", "PASS", "SUPER_LIKE"].includes(action)) {
    throw new Error(`Invalid swipe action '${action}'.`);
  }

  await enforceDistributedRateLimit(env, "swipe", callerUid, 60, 60000);

  return await withPairSwipeLock(`${callerUid}:${targetUserId}`, async () => {
    let lastConflictErr = null;
    for (let attempt = 1; attempt <= MAX_SWIPE_TX_ATTEMPTS; attempt++) {
      try {
        const result = await executeSwipeTransactionAttempt(env, callerUid, targetUserId, action);
        if (result.fcmPayload) {
          sendFcmNotification(env, result.fcmPayload).catch(() => {});
        }
        return result.response;
      } catch (err) {
        if (isRetryableTransactionConflict(err) && attempt < MAX_SWIPE_TX_ATTEMPTS) {
          lastConflictErr = err;
          await new Promise((resolve) => setTimeout(resolve, 15 * attempt));
          continue;
        }
        throw err;
      }
    }
    throw lastConflictErr || new Error("Swipe transaction failed due to concurrent modification.");
  });
}
