/**
 * Shared Entitlement & Quota Calculation Helpers for SparkMeet Cloudflare Workers
 * Always verifies active Premium against users/{uid}/private/details.premiumExpiryDate > now.
 */

import { getDocument } from "./firestore.js";

export const FREE_DAILY_MESSAGE_LIMIT = 20;
export const FREE_DAILY_SWIPE_LIMIT = 50;
export const REWARD_AD_BONUS_AMOUNT = 5;
export const SPOTLIGHT_BOOST_DURATION_MS = 30 * 60 * 1000;

const DAY_MS = 86400000;

export function computeEffectiveUsage(usageData = {}, now = Date.now()) {
  const lastResetTs = Number(usageData?.lastResetTimestamp || 0);
  const isDifferentDay = Math.floor(now / DAY_MS) !== Math.floor(lastResetTs / DAY_MS);

  const dailyMessagesSentCount = isDifferentDay ? 0 : Math.max(0, Number(usageData?.dailyMessagesSentCount || 0));
  const bonusMessagesCount = Math.max(0, Number(usageData?.bonusMessagesCount || 0));
  const dailySwipesCount = isDifferentDay ? 0 : Math.max(0, Number(usageData?.dailySwipesCount || 0));
  const dailyLikesCount = isDifferentDay ? 0 : Math.max(0, Number(usageData?.dailyLikesCount || 0));
  const bonusSwipesCount = Math.max(0, Number(usageData?.bonusSwipesCount || 0));

  const remainingDailyMessages = Math.max(0, FREE_DAILY_MESSAGE_LIMIT - dailyMessagesSentCount);
  const remainingDailySwipes = Math.max(0, FREE_DAILY_SWIPE_LIMIT - dailySwipesCount);

  return {
    dailyMessagesSentCount,
    bonusMessagesCount,
    dailySwipesCount,
    dailyLikesCount,
    bonusSwipesCount,
    lastResetTimestamp: isDifferentDay ? now : lastResetTs,
    isDifferentDay,
    remainingDailyMessages,
    remainingMessages: remainingDailyMessages + bonusMessagesCount,
    remainingDailySwipes,
    remainingSwipes: remainingDailySwipes + bonusSwipesCount,
  };
}

export async function resolveVerifiedPremiumState(env, uid, userData, tx = null, now = Date.now()) {
  if (!userData || userData.isBanned || userData.isSuspended) {
    return {
      isPremium: false,
      premiumExpiryDate: 0,
      hasFlag: false,
    };
  }

  const hasFlag = Boolean(
    userData.isPremium ||
    userData.premiumStatus ||
    userData.subscriptionStatus === "active"
  );

  const privateDoc = await getDocument(env, `users/${uid}/private/details`, tx);
  const rawExpiry = privateDoc?.data?.premiumExpiryDate;
  const premiumExpiryDate = typeof rawExpiry === "number" && Number.isFinite(rawExpiry) ? rawExpiry : 0;

  const isPremium = hasFlag && premiumExpiryDate > now;

  return {
    isPremium,
    premiumExpiryDate,
    hasFlag,
  };
}

export async function handleGetQuotaStatus(env, authUser) {
  const callerUid = authUser.uid;
  const now = Date.now();

  const callerUserDoc = await getDocument(env, `users/${callerUid}`);
  if (!callerUserDoc?.data) {
    const err = new Error("Caller profile not found.");
    err.statusCode = 404;
    throw err;
  }

  const callerData = callerUserDoc.data;
  if (callerData.isBanned || callerData.isSuspended) {
    const err = new Error("Account is banned or suspended.");
    err.statusCode = 403;
    throw err;
  }

  const entitlement = await resolveVerifiedPremiumState(env, callerUid, callerData, null, now);
  const usageDoc = await getDocument(env, `users/${callerUid}/usage/current`);
  const usage = computeEffectiveUsage(usageDoc?.data || {}, now);

  const rawBoostEnd = Math.max(
    Number(callerData.boostEndTime || 0),
    Number(callerData.spotlightUntil || 0),
    Number(usageDoc?.data?.boostEndTime || 0)
  );
  const boostEndTime = Number.isFinite(rawBoostEnd) && rawBoostEnd > now ? rawBoostEnd : 0;

  return {
    success: true,
    isPremium: entitlement.isPremium,
    premiumExpiryDate: entitlement.premiumExpiryDate,
    dailyMessagesLimit: FREE_DAILY_MESSAGE_LIMIT,
    dailyMessagesSentCount: usage.dailyMessagesSentCount,
    bonusMessagesCount: usage.bonusMessagesCount,
    remainingMessages: entitlement.isPremium ? -1 : usage.remainingMessages,
    dailySwipesLimit: FREE_DAILY_SWIPE_LIMIT,
    dailySwipesCount: usage.dailySwipesCount,
    dailyLikesCount: usage.dailyLikesCount,
    bonusSwipesCount: usage.bonusSwipesCount,
    remainingSwipes: entitlement.isPremium ? -1 : usage.remainingSwipes,
    boostEndTime,
    isBoostActive: boostEndTime > now,
  };
}
