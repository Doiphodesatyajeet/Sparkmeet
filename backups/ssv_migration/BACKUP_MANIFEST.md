# SparkMeet — AdMob Server-Side Verification (SSV) Migration Backup Manifest

## Backup Timestamp
2026-11-09T02:13:00-08:00

## Backed-Up & Modified Files
1. `/firestore.rules`
   - Previous state: Had rules for `/users`, `/likes`, `/matches`, `/conversations`, `/calls`, `/notifications`, `/reports`, `/admin_logs`, `/photo_verifications`, `/system_locks`.
   - SSV Migration change: Added read-only owner rule for `/rewarded_ad_sessions/{sessionId}` (`allow read: if isSignedIn() && (resource == null || resource.data.get('userId', '') == request.auth.uid || isAdmin()); allow create, update, delete: if false;`) while keeping `/system_locks/{lockId}` and `/users/{userId}/usage/{docId}` strictly locked (`if false`).

2. `/firestore.indexes.json`
   - Previous state: Empty `indexes: []`.
   - SSV Migration change: Added composite index on `rewarded_ad_sessions` (`userId` ASC, `status` ASC, `createdAt` DESC).

3. `/functions/index.js`
   - Previous state: Used `issueRewardedAdToken` + `claimRewardedAdBonus` with `getRewardSigningSecret()` fallback `"sparkmeet_reward_hmac_secret_v5_zivox"`, and allowed `activateUserBoost` with a client-passed `rewardToken`.
   - SSV Migration change:
     - Removed hardcoded `REWARD_TOKEN_SECRET` fallback completely; configured secrets via Firebase Secret Manager (`defineSecret`).
     - Disabled `issueRewardedAdToken` and `claimRewardedAdBonus` for client-side reward granting.
     - Added `createRewardedAdSession` callable (creates a `PENDING` one-time session in `/rewarded_ad_sessions/{sessionId}`, never grants rewards).
     - Added `admobRewardedSsvCallback` HTTPS endpoint (`functions.https.onRequest`) implementing official Google AdMob SSV ECDSA-SHA256 verification against Google's verifier keys (`https://www.gstatic.com/admob/reward/verifier-keys.json`), key caching, `transaction_id` idempotency (`system_locks/admob_ssv_tx_${transactionId}`), session expiry/UID/purpose validation, and atomic reward granting (including `BOOST`).
     - Added `getRewardedAdSessionStatus` read-only callable for Android client state refresh after `onUserEarnedReward`.
     - Restricted `activateUserBoost` callable exclusively to active server-verified Premium users (rewarded-ad `BOOST` is activated only by `admobRewardedSsvCallback`).

4. `/app/src/main/java/com/example/ads/AdMobManager.kt`
   - Previous state: `showRewardedAd` and `showRewardedInterstitialAd` did not set `ServerSideVerificationOptions` and immediately invoked `onRewardEarned()` when `isPremiumUser == true`.
   - SSV Migration change: Added `ServerSideVerificationOptions.Builder().setCustomData(sessionId).setUserId(userId).build()` attachment on `RewardedAd` and `RewardedInterstitialAd` before showing, and ensured `onRewardEarned` only triggers server state refresh.

5. `/app/src/main/java/com/example/data/repository/SparkRepository.kt`
   - Previous state: `requestAndClaimRewardedAdBonus` called `issueRewardedAdToken` and `claimRewardedAdBonus` directly from the client.
   - SSV Migration change: Added `createRewardedAdSession(purpose)` and `verifyAndRefreshRewardedAdSession(sessionId, purpose)`. Disabled client-side reward claiming; local usage counters are updated only after server SSV confirmation (`status == "GRANTED"`).

6. `/app/src/main/java/com/example/ui/SparkViewModel.kt`, `/app/src/main/java/com/example/ui/screens/LikesScreen.kt`, `/app/src/main/java/com/example/ui/screens/ChatScreen.kt`
   - Previous state: UI screens called `showRewardedAd` directly and invoked `grantBonusMessages` / `grantRewardedReward` inside `onRewardEarned`.
   - SSV Migration change: All rewarded ad flows first call `createRewardedAdSession(purpose)` to get a server-created `sessionId`, pass `sessionId` into `AdMobManager.showRewardedAd` (`ServerSideVerificationOptions.customData`), and on `onUserEarnedReward` only refresh server state (`verifyAndRefreshRewardedAdSession(sessionId, purpose)`).
