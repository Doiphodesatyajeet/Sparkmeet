import { getDocument } from "./firestore.js";

/**
 * Premium requires both a trusted entitlement flag and a valid future expiry.
 * Missing, invalid, or expired expiry fails closed.
 */
export async function hasActivePremiumEntitlement(env, uid, profile, tx, now = Date.now()) {
  const hasPremiumFlag =
    profile?.isPremium === true ||
    profile?.premiumStatus === true;

  if (!hasPremiumFlag) return false;

  const privateDoc = await getDocument(
    env,
    `users/${uid}/private/details`,
    tx
  );

  const expiry = privateDoc?.data?.premiumExpiryDate;

  return (
    typeof expiry === "number" &&
    Number.isFinite(expiry) &&
    expiry > now
  );
}
