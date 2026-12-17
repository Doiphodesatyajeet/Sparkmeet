/**
 * Google Play Billing Subscription Verification for Cloudflare Workers
 * Mirrors functions/index.js `verifyAndActivateSubscription` and Firestore security rules
 * using Google Play Android Publisher API + Firestore REST API v1 transactions.
 */

import { getGoogleAccessToken } from "./googleAuth.js";
import {
  getDocument,
  beginTransaction,
  commitWrites,
  buildSetWrite,
} from "./firestore.js";

const DEFAULT_PACKAGE_NAME = "com.aistudio.sparkmeet.app";
const ANDROID_PUBLISHER_SCOPE = "https://www.googleapis.com/auth/androidpublisher";

// Google Play retains subscriber access for ACTIVE, IN_GRACE_PERIOD, and CANCELED until expiryTime.
// ON_HOLD, PAUSED, PENDING, and EXPIRED never grant Premium.
const ENTITLED_PLAY_STATES = new Set([
  "SUBSCRIPTION_STATE_ACTIVE",
  "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
  "SUBSCRIPTION_STATE_CANCELED",
]);

const PRODUCT_ID_TO_TYPE = {
  sparkmeet_premium: "MATANG_PREMIUM",
  sparkmeet_premium_monthly: "PREMIUM_MONTHLY",
  sparkmeet_premium_annual: "PREMIUM_ANNUAL",
  sparkmeet_vip_monthly: "VIP_MONTHLY",
  sparkmeet_vip_annual: "VIP_ANNUAL",
  monthly: "monthly",
  annual: "annual",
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
};

export class BillingHttpError extends Error {
  constructor(statusCode, message) {
    super(message);
    this.name = "BillingHttpError";
    this.statusCode = statusCode;
  }
}

let customPlayVerifierForTesting = null;
let customPlayAcknowledgerForTesting = null;

const BILLING_RATE_WINDOW_MS = 60 * 1000;
const BILLING_RATE_MAX_REQUESTS = 20;
const billingRateBuckets = new Map();

export function _setCustomPlayVerifierForTesting(verifier) {
  customPlayVerifierForTesting = verifier;
}

export function _setCustomPlayAcknowledgerForTesting(acknowledger) {
  customPlayAcknowledgerForTesting = acknowledger;
}

export function _clearBillingRateLimitForTesting() {
  billingRateBuckets.clear();
}

function enforceBillingRateLimit(callerUid, nowMs = Date.now()) {
  if (billingRateBuckets.size > 2000) {
    for (const [k, entry] of billingRateBuckets.entries()) {
      if (!entry || entry.resetAt <= nowMs) {
        billingRateBuckets.delete(k);
      }
    }
  }

  const current = billingRateBuckets.get(callerUid);
  if (!current || current.resetAt <= nowMs) {
    billingRateBuckets.set(callerUid, {
      count: 1,
      resetAt: nowMs + BILLING_RATE_WINDOW_MS,
    });
    return;
  }

  if (current.count >= BILLING_RATE_MAX_REQUESTS) {
    throw new BillingHttpError(
      429,
      "Too many subscription verification requests. Please wait a minute and try again."
    );
  }
  current.count += 1;
}

function isValidPurchaseToken(token) {
  if (typeof token !== "string") return false;
  const trimmed = token.trim();
  if (trimmed.length < 16 || trimmed.length > 512) return false;
  if (/[\s/?#\\]/.test(trimmed) || trimmed.includes("..")) return false;
  return true;
}

async function fetchGooglePlaySubscriptionV2(env, packageName, purchaseToken) {
  if (customPlayVerifierForTesting) {
    return await customPlayVerifierForTesting({ packageName, purchaseToken });
  }

  const accessToken = await getGoogleAccessToken(env, [ANDROID_PUBLISHER_SCOPE]);
  const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
    packageName
  )}/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchaseToken)}`;

  const res = await fetch(url, {
    method: "GET",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      Accept: "application/json",
    },
  });

  if (!res.ok) {
    throw new BillingHttpError(
      res.status === 404 || res.status === 410 ? 412 : 502,
      `Google Play subscription verification failed (HTTP ${res.status}).`
    );
  }

  return await res.json();
}

async function acknowledgeGooglePlaySubscription(env, packageName, productId, purchaseToken) {
  if (customPlayAcknowledgerForTesting) {
    const res = await customPlayAcknowledgerForTesting({ packageName, productId, purchaseToken });
    if (res === false || (res && res.ok === false)) {
      const status = res?.status || 502;
      throw new BillingHttpError(
        502,
        `Failed to acknowledge Google Play subscription (HTTP ${status}).`
      );
    }
    return;
  }

  const accessToken = await getGoogleAccessToken(env, [ANDROID_PUBLISHER_SCOPE]);
  const ackUrl = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
    packageName
  )}/purchases/subscriptions/${encodeURIComponent(productId)}/tokens/${encodeURIComponent(
    purchaseToken
  )}:acknowledge`;

  let ackRes;
  try {
    ackRes = await fetch(ackUrl, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({}),
    });
  } catch (_networkErr) {
    throw new BillingHttpError(
      503,
      "Network error while acknowledging Google Play subscription."
    );
  }

  if (ackRes.status !== 200 && ackRes.status !== 204) {
    throw new BillingHttpError(
      502,
      `Failed to acknowledge Google Play subscription (HTTP ${ackRes.status}).`
    );
  }
}

async function revokeSubscriptionIfOwned(
  env,
  {
    callerUid,
    cleanToken,
    productId,
    subscriptionType,
    verifiedExpiryTime,
    subscriptionState,
    acknowledgementState,
    now,
  }
) {
  const tokenLockPath = `system_locks/purchase_${cleanToken}`;
  const userPath = `users/${callerUid}`;
  const privateDetailsPath = `users/${callerUid}/private/details`;
  const subPath = `users/${callerUid}/subscriptions/${subscriptionType}`;

  const tx = await beginTransaction(env);
  const [tokenSnap, userSnap, privateSnap] = await Promise.all([
    getDocument(env, tokenLockPath, tx),
    getDocument(env, userPath, tx),
    getDocument(env, privateDetailsPath, tx),
  ]);

  const lockOwner = tokenSnap?.data?.userId;
  const isLockOwnedByCaller = lockOwner === callerUid;
  const isLockSuperseded = tokenSnap?.data?.status === "SUPERSEDED";
  const currentStoredToken =
    typeof privateSnap?.data?.purchaseToken === "string"
      ? privateSnap.data.purchaseToken.trim()
      : "";
  const isDifferentActiveTokenStored =
    currentStoredToken.length > 0 && currentStoredToken !== cleanToken;
  const isCurrentTokenMatch = currentStoredToken === cleanToken;

  if (
    !userSnap?.data ||
    !isLockOwnedByCaller ||
    isLockSuperseded ||
    !isCurrentTokenMatch
  ) {
    return {
      revoked: false,
      superseded: isLockSuperseded || isDifferentActiveTokenStored,
    };
  }

  const writes = [
    buildSetWrite(
      env,
      tokenLockPath,
      {
        status: subscriptionState || "INACTIVE",
        expiryTime: verifiedExpiryTime,
        subscriptionState: subscriptionState || "INACTIVE",
        acknowledgementState,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      userPath,
      {
        isPremium: false,
        premiumStatus: false,
        premiumType: "",
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      privateDetailsPath,
      {
        userId: callerUid,
        premiumExpiryDate: verifiedExpiryTime,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      subPath,
      {
        userId: callerUid,
        productId,
        subscriptionType,
        purchaseToken: cleanToken,
        expiryTime: verifiedExpiryTime,
        status: subscriptionState || "INACTIVE",
        subscriptionState: subscriptionState || "INACTIVE",
        acknowledgementState,
        verifiedByServer: true,
        updatedAt: now,
      },
      true
    ),
  ];
  await commitWrites(env, writes, tx);
  return { revoked: true, superseded: false };
}

export async function handleVerifyAndActivateSubscription(env, authUser, body) {
  const callerUid = typeof authUser?.uid === "string" ? authUser.uid.trim() : "";
  if (!callerUid) {
    throw new BillingHttpError(401, "Authenticated Firebase UID is required.");
  }

  if (!body || typeof body !== "object" || Array.isArray(body)) {
    throw new BillingHttpError(400, "Valid JSON object body is required.");
  }

  enforceBillingRateLimit(callerUid);

  const expectedPackageName =
    (typeof env?.PACKAGE_NAME === "string" && env.PACKAGE_NAME.trim()) || DEFAULT_PACKAGE_NAME;
  if (body.packageName !== undefined && typeof body.packageName !== "string") {
    throw new BillingHttpError(400, "packageName must be a string.");
  }
  const packageName =
    typeof body.packageName === "string" && body.packageName.trim()
      ? body.packageName.trim()
      : expectedPackageName;

  if (packageName.length > 128 || packageName !== expectedPackageName) {
    throw new BillingHttpError(
      403,
      `Invalid package name '${packageName.slice(0, 64)}'. Expected '${expectedPackageName}'.`
    );
  }

  const cleanToken = typeof body.purchaseToken === "string" ? body.purchaseToken.trim() : "";
  if (!isValidPurchaseToken(cleanToken)) {
    throw new BillingHttpError(400, "Valid purchaseToken is required.");
  }

  // 1. Verify purchase directly with Google Play Android Publisher API (subscriptionsv2.get)
  let subV2;
  try {
    subV2 = await fetchGooglePlaySubscriptionV2(env, expectedPackageName, cleanToken);
  } catch (err) {
    if (err instanceof BillingHttpError) throw err;
    throw new BillingHttpError(
      502,
      `Google Play purchase verification failed: ${err?.message || "API error"}.`
    );
  }

  if (!subV2 || typeof subV2 !== "object") {
    throw new BillingHttpError(502, "Invalid response from Google Play Developer API.");
  }

  if (subV2.packageName && subV2.packageName !== expectedPackageName) {
    throw new BillingHttpError(403, "Google Play purchase record package name mismatch.");
  }

  // 2. Enforce strict ownership binding: obfuscatedExternalAccountId === authenticated Firebase UID
  const extIds = subV2.externalAccountIdentifiers || {};
  const ownerAccountId = String(
    extIds.obfuscatedExternalAccountId ||
      extIds.obfuscatedExternalProfileId ||
      subV2.obfuscatedExternalAccountId ||
      ""
  ).trim();

  if (!ownerAccountId || ownerAccountId !== callerUid) {
    throw new BillingHttpError(
      403,
      "Purchase ownership verification failed: obfuscatedExternalAccountId does not match authenticated user."
    );
  }

  // 3. Validate lineItems & allowlisted product ID mapping (fail closed for unknown products)
  const lineItem = Array.isArray(subV2.lineItems) ? subV2.lineItems[0] : null;
  const productId = typeof lineItem?.productId === "string" ? lineItem.productId.trim() : "";
  const subscriptionType = PRODUCT_ID_TO_TYPE[productId.toLowerCase()];

  if (!productId || !subscriptionType) {
    throw new BillingHttpError(
      403,
      `Unrecognized or unauthorized Google Play productId '${productId}'.`
    );
  }

  const now = Date.now();
  const parsedPurchaseTime = subV2.startTime ? Date.parse(subV2.startTime) : now;
  const verifiedPurchaseTime =
    Number.isFinite(parsedPurchaseTime) && parsedPurchaseTime > 0 ? parsedPurchaseTime : now;
  const parsedExpiryTime = lineItem?.expiryTime ? Date.parse(lineItem.expiryTime) : NaN;
  const verifiedExpiryTime = Number.isFinite(parsedExpiryTime) ? parsedExpiryTime : 0;

  const subscriptionState = String(subV2.subscriptionState || "");
  let acknowledgementState = String(subV2.acknowledgementState || "");
  const isAutoRenewing =
    subscriptionState === "SUBSCRIPTION_STATE_CANCELED"
      ? false
      : Boolean(lineItem?.autoRenewingPlan?.autoRenewEnabled);
  const linkedPurchaseToken =
    typeof subV2.linkedPurchaseToken === "string" ? subV2.linkedPurchaseToken.trim() : "";

  const isStateEntitled = ENTITLED_PLAY_STATES.has(subscriptionState);
  const isNotExpired = verifiedExpiryTime > now;

  // 4. Never acknowledge invalid, pending, expired, paused, on-hold, or past/equal-expiry canceled purchases.
  // Safely revoke any prior entitlement ONLY when this token is still the active (non-superseded) token.
  if (!isStateEntitled || !isNotExpired) {
    const revokeResult = await revokeSubscriptionIfOwned(env, {
      callerUid,
      cleanToken,
      productId,
      subscriptionType,
      verifiedExpiryTime,
      subscriptionState,
      acknowledgementState,
      now,
    });

    if (revokeResult.superseded) {
      throw new BillingHttpError(
        409,
        "This purchase has been superseded by a newer subscription and cannot be restored."
      );
    }

    throw new BillingHttpError(
      412,
      `Subscription cannot be activated (state=${subscriptionState || "UNKNOWN"}, expired=${!isNotExpired}).`
    );
  }

  const tokenLockPath = `system_locks/purchase_${cleanToken}`;
  const hasLinkedToken =
    isValidPurchaseToken(linkedPurchaseToken) && linkedPurchaseToken !== cleanToken;
  const linkedLockPath = hasLinkedToken ? `system_locks/purchase_${linkedPurchaseToken}` : null;
  const userPath = `users/${callerUid}`;
  const privateDetailsPath = `users/${callerUid}/private/details`;
  const subPath = `users/${callerUid}/subscriptions/${subscriptionType}`;

  // 5. Pre-validate user profile, ban status, replay lock, and superseded status BEFORE acknowledging.
  const [preUserSnap, preTokenSnap, preLinkedSnap] = await Promise.all([
    getDocument(env, userPath),
    getDocument(env, tokenLockPath),
    linkedLockPath ? getDocument(env, linkedLockPath) : Promise.resolve(null),
  ]);

  if (!preUserSnap?.data) {
    throw new BillingHttpError(404, "User profile not found.");
  }
  if (preUserSnap.data.isBanned === true || preUserSnap.data.isSuspended === true) {
    throw new BillingHttpError(
      403,
      "User account is banned or suspended and cannot activate a subscription."
    );
  }
  if (preTokenSnap?.data?.userId && preTokenSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Purchase token is already bound to another account.");
  }
  if (preTokenSnap?.data?.status === "SUPERSEDED") {
    throw new BillingHttpError(
      409,
      "This purchase has been superseded by a newer subscription and cannot be restored."
    );
  }
  if (preLinkedSnap?.data?.userId && preLinkedSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Linked renewal purchase token belongs to another account.");
  }

  // 6. Acknowledge only when PENDING and only after all Play + ownership + user checks pass.
  // Already-acknowledged purchases skip this step idempotently so retries finish Firestore activation.
  if (acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
    await acknowledgeGooglePlaySubscription(env, expectedPackageName, productId, cleanToken);
    acknowledgementState = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED";
  } else if (acknowledgementState !== "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED") {
    throw new BillingHttpError(
      412,
      `Subscription acknowledgement state '${acknowledgementState || "UNKNOWN"}' is not confirmed.`
    );
  }

  // 7. Atomically lock token, supersede linked renewal token, and activate entitlement in Firestore.
  const tx = await beginTransaction(env);
  const reads = [getDocument(env, tokenLockPath, tx), getDocument(env, userPath, tx)];
  if (linkedLockPath) {
    reads.push(getDocument(env, linkedLockPath, tx));
  }
  const [tokenSnap, userSnap, linkedSnap] = await Promise.all(reads);

  if (!userSnap?.data) {
    throw new BillingHttpError(404, "User profile not found.");
  }
  if (userSnap.data.isBanned === true || userSnap.data.isSuspended === true) {
    throw new BillingHttpError(
      403,
      "User account is banned or suspended and cannot activate a subscription."
    );
  }
  if (tokenSnap?.data?.userId && tokenSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Purchase token is already bound to another account.");
  }
  if (tokenSnap?.data?.status === "SUPERSEDED") {
    throw new BillingHttpError(
      409,
      "This purchase has been superseded by a newer subscription and cannot be restored."
    );
  }
  if (linkedSnap?.data?.userId && linkedSnap.data.userId !== callerUid) {
    throw new BillingHttpError(409, "Linked renewal purchase token belongs to another account.");
  }

  const writes = [];
  if (linkedLockPath) {
    writes.push(
      buildSetWrite(
        env,
        linkedLockPath,
        {
          userId: callerUid,
          status: "SUPERSEDED",
          supersededAt: now,
          updatedAt: now,
        },
        true
      )
    );
  }

  writes.push(
    buildSetWrite(
      env,
      tokenLockPath,
      {
        userId: callerUid,
        packageName: expectedPackageName,
        productId,
        subscriptionType,
        purchaseTime: verifiedPurchaseTime,
        expiryTime: verifiedExpiryTime,
        subscriptionState,
        acknowledgementState,
        status: "ACTIVE",
        verifiedAt: now,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      userPath,
      {
        isPremium: true,
        premiumStatus: true,
        premiumType: subscriptionType,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      privateDetailsPath,
      {
        userId: callerUid,
        premiumExpiryDate: verifiedExpiryTime,
        purchaseToken: cleanToken,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      subPath,
      {
        userId: callerUid,
        packageName: expectedPackageName,
        productId,
        subscriptionType,
        purchaseToken: cleanToken,
        purchaseTime: verifiedPurchaseTime,
        expiryTime: verifiedExpiryTime,
        isAutoRenewing,
        subscriptionState,
        acknowledgementState,
        status: "ACTIVE",
        verifiedByServer: true,
        updatedAt: now,
      },
      true
    )
  );

  await commitWrites(env, writes, tx);

  return {
    success: true,
    status: "active",
    userId: callerUid,
    productId,
    subscriptionType,
    purchaseTime: verifiedPurchaseTime,
    expiryTime: verifiedExpiryTime,
    isAutoRenewing,
    subscriptionState,
    acknowledgementState,
  };
}
