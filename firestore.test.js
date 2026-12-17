const { test, describe, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require("@firebase/rules-unit-testing");

// Compat wrappers around RulesTestContext.firestore()
function doc(db, ...segments) {
  return db.doc(segments.join("/"));
}
function getDoc(docRef) {
  return docRef.get();
}
function setDoc(docRef, data, options) {
  return options ? docRef.set(data, options) : docRef.set(data);
}
function updateDoc(docRef, data) {
  return docRef.update(data);
}
function deleteDoc(docRef) {
  return docRef.delete();
}
function writeBatch(db) {
  return db.batch();
}

const PROJECT_ID = "zivox-430e7";
const RULES_PATH = path.resolve(__dirname, "firestore.rules");

let testEnv;

function getDb(uid, tokenClaims = {}) {
  if (!uid) {
    return testEnv.unauthenticatedContext().firestore();
  }
  return testEnv.authenticatedContext(uid, tokenClaims).firestore();
}

function getAdminClientDb(uid = "admin_user") {
  return testEnv.authenticatedContext(uid, { admin: true, role: "admin" }).firestore();
}

async function seedApprovedUsers(uid1 = "alice", uid2 = "bob") {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await setDoc(doc(db, "users", uid1), {
      userId: uid1,
      uid: uid1,
      name: "Alice",
      age: 24,
      gender: "Women",
      role: "user",
      isAdmin: false,
      isVerified: true,
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      premiumStatus: false,
      premiumType: "",
    });
    await setDoc(doc(db, "users", uid1, "private", "details"), {
      userId: uid1,
      email: "alice@example.com",
      birthDate: "2002-04-10",
      birthday: "2002-04-10",
      dateOfBirth: "2002-04-10",
    });
    await setDoc(doc(db, "users", uid2), {
      userId: uid2,
      uid: uid2,
      name: "Bob",
      age: 26,
      gender: "Men",
      role: "user",
      isAdmin: false,
      isVerified: true,
      verificationStatus: "approved",
      isBanned: false,
      isSuspended: false,
      isPremium: false,
      premiumStatus: false,
      premiumType: "",
    });
    await setDoc(doc(db, "users", uid2, "private", "details"), {
      userId: uid2,
      email: "bob@example.com",
      birthDate: "2000-04-10",
      birthday: "2000-04-10",
      dateOfBirth: "2000-04-10",
    });
  });
}

describe("SparkMeet Fourth Security Hardening Pass — Firestore Rules Emulator Suite", () => {
  before(async () => {
    const rules = fs.readFileSync(RULES_PATH, "utf8");
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        rules,
        host: "127.0.0.1",
        port: 8085,
      },
    });
  });

  after(async () => {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  // ===========================================================================
  // 1. AGE, CALENDAR DOB VALIDATION & ALTERNATE PRIVATE DOC ID PROTECTION
  // ===========================================================================
  describe("1. Age, Calendar DOB Security & Alternate Private Document ID Protection", () => {
    test("Rejects under-18 DOB, rejects invalid calendar dates (2000-02-31, 2001-02-29, 1999-04-31), and accepts valid leap-year DOB (2000-02-29)", async () => {
      const aliceDb = getDb("alice");

      // 1. Under-18 birthDate in /users/alice/private/details is rejected
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "private", "details"), {
          userId: "alice",
          email: "alice@example.com",
          birthDate: "2012-06-15",
          birthday: "2012-06-15",
          dateOfBirth: "2012-06-15",
        })
      );

      // 2. Invalid calendar dates (Feb 31, non-leap Feb 29, Apr 31, Jun 31, Sep 31, Nov 31) are rejected
      for (const invalidDob of [
        "2000-02-31",
        "2001-02-29",
        "1999-04-31",
        "1998-06-31",
        "1997-09-31",
        "1996-11-31",
      ]) {
        await assertFails(
          setDoc(doc(aliceDb, "users", "alice", "private", "details"), {
            userId: "alice",
            email: "alice@example.com",
            birthDate: invalidDob,
            birthday: invalidDob,
            dateOfBirth: invalidDob,
          })
        );
      }

      // 3. Valid leap-year DOB (2000-02-29) succeeds
      const leapDb = getDb("leap_user");
      await assertSucceeds(
        setDoc(doc(leapDb, "users", "leap_user", "private", "details"), {
          userId: "leap_user",
          email: "leap@example.com",
          birthDate: "2000-02-29",
          birthday: "2000-02-29",
          dateOfBirth: "2000-02-29",
        })
      );

      // 4. Under-18 age on public /users/alice is rejected
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          userId: "alice",
          uid: "alice",
          name: "Alice",
          age: 17,
          role: "user",
          isAdmin: false,
          isVerified: false,
          verificationStatus: "not_submitted",
          isBanned: false,
          isSuspended: false,
        })
      );

      // 5. Completing onboarding (onboardingCompleted: true) WITHOUT a valid 18+ private DOB is rejected
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          userId: "alice",
          uid: "alice",
          name: "Alice",
          age: 25,
          onboardingCompleted: true,
          profileCompleted: true,
          isProfileComplete: true,
          role: "user",
          isAdmin: false,
          isVerified: false,
          verificationStatus: "not_submitted",
          isBanned: false,
          isSuspended: false,
        })
      );

      // 6. Atomic batch with valid 18+ private DOB (born 2000 -> age ~26) but spoofed public age (age: 35) is rejected
      const badAgeBatch = writeBatch(aliceDb);
      badAgeBatch.set(doc(aliceDb, "users", "alice", "private", "details"), {
        userId: "alice",
        email: "alice@example.com",
        birthDate: "2000-05-15",
        birthday: "2000-05-15",
        dateOfBirth: "2000-05-15",
      });
      badAgeBatch.set(doc(aliceDb, "users", "alice"), {
        userId: "alice",
        uid: "alice",
        name: "Alice",
        age: 35,
        onboardingCompleted: true,
        role: "user",
        isAdmin: false,
        isVerified: false,
        verificationStatus: "not_submitted",
        isBanned: false,
        isSuspended: false,
      });
      await assertFails(badAgeBatch.commit());

      // 7. Atomic batch with valid 18+ private DOB (born 2000-05-15 -> age 26 in Nov 2026) and matching public age (26) succeeds
      const validBatch = writeBatch(aliceDb);
      validBatch.set(doc(aliceDb, "users", "alice", "private", "details"), {
        userId: "alice",
        email: "alice@example.com",
        birthDate: "2000-05-15",
        birthday: "2000-05-15",
        dateOfBirth: "2000-05-15",
      });
      validBatch.set(doc(aliceDb, "users", "alice"), {
        userId: "alice",
        uid: "alice",
        name: "Alice",
        age: 26,
        onboardingCompleted: true,
        profileCompleted: true,
        isProfileComplete: true,
        role: "user",
        isAdmin: false,
        isVerified: false,
        verificationStatus: "not_submitted",
        isBanned: false,
        isSuspended: false,
      });
      await assertSucceeds(validBatch.commit());
    });

    test("Blocks DOB modification, blocks deleting private/details, and blocks alternate private document IDs", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // Alternate private document IDs (e.g. /users/alice/private/alt_details) are strictly denied
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "private", "alt_details"), {
          userId: "alice",
          birthDate: "1995-01-01",
        })
      );
      await assertFails(getDoc(doc(aliceDb, "users", "alice", "private", "alt_details")));

      // Alice cannot modify her birthDate once set in /users/alice/private/details
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice", "private", "details"), {
          birthDate: "1998-04-10",
          birthday: "1998-04-10",
        })
      );

      // Alice cannot delete /users/alice/private/details to reset her DOB
      await assertFails(deleteDoc(doc(aliceDb, "users", "alice", "private", "details")));

      // Bob cannot read Alice's private/details
      await assertFails(getDoc(doc(bobDb, "users", "alice", "private", "details")));
    });
  });

  // ===========================================================================
  // 2. PREMIUM ENTITLEMENTS, SUBSCRIPTIONS & USAGE COUNTER PROTECTION
  // ===========================================================================
  describe("2. Premium Entitlements, Subscriptions & Usage Counter Protection (Fourth Pass)", () => {
    test("Rejects premium self-grant on create and update, rejects coins/premiumExpiryDate/purchaseToken in private/details, and blocks direct client writes to /subscriptions", async () => {
      const aliceDb = getDb("alice");
      const basePublic = {
        userId: "alice",
        uid: "alice",
        name: "Alice",
        age: 24,
        role: "user",
        isAdmin: false,
        isVerified: false,
        verificationStatus: "not_submitted",
        isBanned: false,
        isSuspended: false,
      };

      // 1. Rejects creating /users/alice with isPremium: true, premiumStatus: true, or premiumType: "GOLD"
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          isPremium: true,
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          premiumStatus: true,
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          premiumType: "GOLD",
        })
      );

      // 2. Valid non-premium user creation succeeds
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          isPremium: false,
          premiumStatus: false,
          premiumType: "",
        })
      );

      // 3. Rejects updating /users/alice to self-grant isPremium, premiumStatus, or premiumType
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice"), {
          isPremium: true,
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice"), {
          premiumStatus: true,
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice"), {
          premiumType: "PLATINUM",
        })
      );

      // 4. Rejects setting coins, premiumExpiryDate, or purchaseToken in /users/alice/private/details on create or update
      for (const entitlementField of [
        { coins: 99999 },
        { premiumExpiryDate: Date.now() + 86400000 },
        { purchaseToken: "forged_token_123456" },
        { isPremium: true },
        { premiumStatus: true },
        { premiumType: "GOLD" },
      ]) {
        await assertFails(
          setDoc(doc(aliceDb, "users", "alice", "private", "details"), {
            userId: "alice",
            email: "alice@example.com",
            birthDate: "2002-04-10",
            ...entitlementField,
          })
        );
      }

      // Create valid private/details first, then verify update with coins/premiumExpiryDate is also rejected
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "alice", "private", "details"), {
          userId: "alice",
          email: "alice@example.com",
          birthDate: "2002-04-10",
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice", "private", "details"), {
          coins: 5000,
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice", "private", "details"), {
          premiumExpiryDate: Date.now() + 86400000,
        })
      );

      // 5. Rejects direct client create, update, and delete on /users/alice/subscriptions/{subId}
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "subscriptions", "GOLD"), {
          subscriptionType: "GOLD",
          status: "ACTIVE",
        })
      );
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "users", "alice", "subscriptions", "GOLD"), {
          subscriptionType: "GOLD",
          status: "ACTIVE",
        });
      });
      // Owner can read their subscription but cannot update or delete it
      await assertSucceeds(getDoc(doc(aliceDb, "users", "alice", "subscriptions", "GOLD")));
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice", "subscriptions", "GOLD"), {
          expiryTime: Date.now() + 999999999,
        })
      );
      await assertFails(deleteDoc(doc(aliceDb, "users", "alice", "subscriptions", "GOLD")));
    });

    test("Rejects client tampering with usage counters on /users/{userId} and blocks all direct client writes to /users/{userId}/usage/{docId}", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");

      // 1. Rejects creating a user document with pre-populated usage counters (e.g. bonusSwipesCount: 999)
      const newDb = getDb("charlie");
      await assertFails(
        setDoc(doc(newDb, "users", "charlie"), {
          userId: "charlie",
          uid: "charlie",
          name: "Charlie",
          age: 25,
          role: "user",
          isAdmin: false,
          isVerified: false,
          verificationStatus: "not_submitted",
          isBanned: false,
          isSuspended: false,
          bonusSwipesCount: 999,
        })
      );

      // 2. Rejects updating any protected usage counter on /users/alice
      for (const counterPatch of [
        { dailySwipesCount: 0 },
        { bonusSwipesCount: 500 },
        { dailyMessagesSentCount: 0 },
        { bonusMessagesCount: 500 },
        { boostEndTime: Date.now() + 3600000 },
        { lastResetTimestamp: 0 },
        { lastDailyBonusDate: "1999-01-01" },
      ]) {
        await assertFails(updateDoc(doc(aliceDb, "users", "alice"), counterPatch));
      }

      // 3. Rejects direct client create, update, and delete on /users/alice/usage/daily
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "usage", "daily"), {
          dailySwipesCount: 0,
          bonusSwipesCount: 999,
        })
      );
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "users", "alice", "usage", "daily"), {
          dailySwipesCount: 10,
          bonusSwipesCount: 5,
        });
      });
      await assertSucceeds(getDoc(doc(aliceDb, "users", "alice", "usage", "daily")));
      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice", "usage", "daily"), {
          bonusSwipesCount: 100,
        })
      );
      await assertFails(deleteDoc(doc(aliceDb, "users", "alice", "usage", "daily")));
    });
  });

  // ===========================================================================
  // 3. PUBLIC PROFILE SCHEMA ALLOWLIST & FIELD LEAKAGE PREVENTION
  // ===========================================================================
  describe("3. Public Profile Schema Allowlist & Field Leakage Prevention", () => {
    test("Rejects sensitive fields, unknown arbitrary fields, non-HTTPS photo URLs, and oversized strings on /users/{userId}", async () => {
      const aliceDb = getDb("alice");
      const basePublic = {
        userId: "alice",
        uid: "alice",
        name: "Alice",
        age: 24,
        role: "user",
        isAdmin: false,
        isVerified: false,
        verificationStatus: "not_submitted",
        isBanned: false,
        isSuspended: false,
      };

      // Rejects sensitive fields (email, birthDate, fcmToken, latitude, purchaseToken)
      for (const forbidden of [
        { email: "alice@example.com" },
        { birthDate: "2002-04-10" },
        { fcmToken: "tok_123" },
        { latitude: 19.07, longitude: 72.87 },
        { purchaseToken: "billing_tok" },
      ]) {
        await assertFails(setDoc(doc(aliceDb, "users", "alice"), { ...basePublic, ...forbidden }));
      }

      // Rejects unknown arbitrary fields not in the strict allowlist
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          secretInternalField: "leaked_value",
        })
      );

      // Rejects non-HTTPS photoUrl
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          photoUrl: "http://insecure.example.com/photo.jpg",
        })
      );

      // Rejects oversized bio (> 1000 chars)
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          bio: "x".repeat(1005),
        })
      );

      // Allows valid public profile with HTTPS photoUrls and Discover fields
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "alice"), {
          ...basePublic,
          gender: "Women",
          bio: "Hiking and photography",
          city: "Mumbai",
          country: "India",
          photoUrl: "https://cdn.example.com/alice.jpg",
          photoUrls: ["https://cdn.example.com/alice.jpg"],
          interests: ["Music", "Travel"],
        })
      );
    });

    test("Blocks normal users from escalating verificationStatus, isVerified, role, or isAdmin", async () => {
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "users", "alice"), {
          userId: "alice",
          uid: "alice",
          name: "Alice",
          age: 24,
          role: "user",
          isAdmin: false,
          isVerified: false,
          verificationStatus: "pending",
          isBanned: false,
          isSuspended: false,
        });
      });
      const aliceDb = getDb("alice");

      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice"), {
          isAdmin: true,
          role: "admin",
        })
      );

      await assertFails(
        updateDoc(doc(aliceDb, "users", "alice"), {
          verificationStatus: "approved",
          isVerified: true,
        })
      );
    });
  });

  // ===========================================================================
  // 4. BIDIRECTIONAL BLOCK ENFORCEMENT (BOTH DIRECTIONS)
  // ===========================================================================
  describe("4. Bidirectional Block Enforcement", () => {
    test("Prevents likes, matches, conversations, messages, and calls in both block directions (A blocks B and B blocks A)", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // Direction 1: Alice blocks Bob
      await assertSucceeds(
        setDoc(doc(aliceDb, "blocks", "alice_bob"), {
          blockerId: "alice",
          blockedUserId: "bob",
          createdAt: Date.now(),
        })
      );

      // Neither Alice (blocker) nor Bob (blocked) can like each other
      await assertFails(
        setDoc(doc(aliceDb, "likes", "alice_bob"), {
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        })
      );
      await assertFails(
        setDoc(doc(bobDb, "likes", "bob_alice"), {
          fromUid: "bob",
          toUid: "alice",
          timestamp: Date.now(),
        })
      );

      // Even if mutual likes existed prior, neither can create a match, conversation, or call while blocked
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, "likes", "alice_bob"), { fromUid: "alice", toUid: "bob" });
        await setDoc(doc(db, "likes", "bob_alice"), { fromUid: "bob", toUid: "alice" });
      });

      await assertFails(
        setDoc(doc(aliceDb, "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
        })
      );
      await assertFails(
        setDoc(doc(bobDb, "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
        })
      );

      // Alice unblocks Bob, then Direction 2: Bob blocks Alice
      await assertSucceeds(deleteDoc(doc(aliceDb, "blocks", "alice_bob")));
      await assertSucceeds(
        setDoc(doc(bobDb, "blocks", "bob_alice"), {
          blockerId: "bob",
          blockedUserId: "alice",
          createdAt: Date.now(),
        })
      );

      // Seed existing match and conversation, then verify both Alice and Bob are blocked from sending messages, updating conversation, or starting calls
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
        });
        await setDoc(doc(db, "conversations", "alice_bob"), {
          conversationId: "alice_bob",
          participantIds: ["alice", "bob"],
          participants: ["alice", "bob"],
        });
      });

      await assertFails(
        setDoc(doc(aliceDb, "conversations", "alice_bob", "messages", "msg_blocked_1"), {
          messageId: "msg_blocked_1",
          conversationId: "alice_bob",
          senderId: "alice",
          receiverId: "bob",
          messageText: "Blocked message from Alice",
          type: "TEXT",
          status: "SENT",
          isRead: false,
          isDelivered: false,
          seen: false,
          isSeen: false,
          isUnsent: false,
        })
      );
      await assertFails(
        setDoc(doc(bobDb, "conversations", "alice_bob", "messages", "msg_blocked_2"), {
          messageId: "msg_blocked_2",
          conversationId: "alice_bob",
          senderId: "bob",
          receiverId: "alice",
          messageText: "Blocked message from Bob",
          type: "TEXT",
          status: "SENT",
          isRead: false,
          isDelivered: false,
          seen: false,
          isSeen: false,
          isUnsent: false,
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "conversations", "alice_bob"), {
          lastMessage: "Should fail",
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "calls", "call_blocked"), {
          callId: "call_blocked",
          callerId: "alice",
          receiverId: "bob",
          callType: "AUDIO_CALL",
          status: "RINGING",
        })
      );
    });
  });

  // ===========================================================================
  // 5. DIRECT FIRESTORE LIKE & SWIPE WRITES CANNOT BYPASS USAGE LIMITS (FIFTH PASS)
  // ===========================================================================
  describe("5. Direct Firestore Like Writes Cannot Bypass Usage Limits & Match Integrity (Fifth Pass)", () => {
    test("Denies all direct client writes to /likes, /users/{uid}/likes, /users/{uid}/likes_received, /users/{uid}/swipes, and /users/{uid}/passes", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");

      // 1. Direct client creation on /likes/{likeId} is denied even when Alice is approved and under quota
      await assertFails(
        setDoc(doc(aliceDb, "likes", "alice_bob"), {
          userId: "alice",
          targetUserId: "bob",
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        })
      );

      // 2. Direct client creation on /users/alice/likes/bob is denied
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "likes", "bob"), {
          userId: "alice",
          targetUserId: "bob",
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        })
      );

      // 3. Direct client creation on /users/bob/likes_received/alice is denied
      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "likes_received", "alice"), {
          userId: "alice",
          targetUserId: "bob",
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        })
      );

      // 4. Direct client creation on /users/alice/swipes/bob and /users/alice/passes/bob is denied
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "swipes", "bob"), {
          userId: "alice",
          targetUserId: "bob",
          action: "LIKE",
          timestamp: Date.now(),
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "passes", "bob"), {
          userId: "alice",
          targetUserId: "bob",
          action: "PASS",
          timestamp: Date.now(),
        })
      );
    });

    test("Enforces mutual likes for matches, approval + match for conversations, and immutable participantIds", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");

      // Fake match without mutual likes fails
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "likes", "alice_bob"), {
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        });
      });
      await assertFails(
        setDoc(doc(aliceDb, "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
        })
      );

      // Once both server-verified likes exist, match and conversation creation succeed
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "likes", "bob_alice"), {
          fromUid: "bob",
          toUid: "alice",
          timestamp: Date.now(),
        });
      });
      await assertSucceeds(
        setDoc(doc(aliceDb, "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
          userIds: ["alice", "bob"],
          user1Id: "alice",
          user2Id: "bob",
          createdAt: Date.now(),
        })
      );

      // Conversation creation succeeds when matched and both approved
      await assertSucceeds(
        setDoc(doc(aliceDb, "conversations", "alice_bob"), {
          conversationId: "alice_bob",
          participantIds: ["alice", "bob"],
          participants: ["alice", "bob"],
          user1Id: "alice",
          user2Id: "bob",
          lastMessage: "Hi!",
          createdAt: Date.now(),
        })
      );

      // Participant IDs cannot be changed on match or conversation
      await assertFails(
        updateDoc(doc(aliceDb, "matches", "alice_bob"), {
          participantIds: ["alice", "charlie"],
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "conversations", "alice_bob"), {
          participantIds: ["alice", "charlie"],
        })
      );
    });
  });

  // ===========================================================================
  // 6. DIRECT FIRESTORE MESSAGE WRITES CANNOT BYPASS USAGE LIMITS (FIFTH PASS)
  // ===========================================================================
  describe("6. Direct Firestore Message Writes Cannot Bypass Usage Limits, While Preserving Read Receipts & Unsend (Fifth Pass)", () => {
    beforeEach(async () => {
      await seedApprovedUsers("alice", "bob");
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
        });
        await setDoc(doc(db, "conversations", "alice_bob"), {
          conversationId: "alice_bob",
          participantIds: ["alice", "bob"],
          participants: ["alice", "bob"],
        });
      });
    });

    test("Denies all direct client message creation on /conversations/{convId}/messages/{msgId} so usage limits cannot be bypassed, while validating read receipts, deletedForUsers, and unsend", async () => {
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // 1. Direct client message creation is strictly denied (must go through sendChatMessageSecure callable)
      await assertFails(
        setDoc(doc(aliceDb, "conversations", "alice_bob", "messages", "msg_direct_bypass"), {
          messageId: "msg_direct_bypass",
          id: "msg_direct_bypass",
          conversationId: "alice_bob",
          senderId: "alice",
          fromUid: "alice",
          receiverId: "bob",
          toUid: "bob",
          messageText: "Attempting to bypass server message quota!",
          text: "Attempting to bypass server message quota!",
          type: "TEXT",
          status: "SENT",
          isRead: false,
          isDelivered: false,
          seen: false,
          isSeen: false,
          isUnsent: false,
          deletedForUsers: [],
          timestamp: Date.now(),
        })
      );

      // 2. Seed a server-created message (as written by sendChatMessageSecure)
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "conversations", "alice_bob", "messages", "msg1"), {
          messageId: "msg1",
          id: "msg1",
          conversationId: "alice_bob",
          senderId: "alice",
          fromUid: "alice",
          receiverId: "bob",
          toUid: "bob",
          messageText: "Hello Bob!",
          text: "Hello Bob!",
          type: "TEXT",
          status: "SENT",
          isRead: false,
          isDelivered: false,
          seen: false,
          isSeen: false,
          isUnsent: false,
          deletedForUsers: [],
          serverVerified: true,
          timestamp: Date.now(),
        });
      });

      // Rejects non-boolean isRead on update
      await assertFails(
        updateDoc(doc(bobDb, "conversations", "alice_bob", "messages", "msg1"), {
          isRead: "true_string",
        })
      );

      // Rejects invalid status value (not in ['SENT', 'DELIVERED', 'READ', 'SEEN'])
      await assertFails(
        updateDoc(doc(bobDb, "conversations", "alice_bob", "messages", "msg1"), {
          status: "ARBITRARY_STATUS",
        })
      );

      // Rejects adding a non-participant UID to deletedForUsers
      await assertFails(
        updateDoc(doc(aliceDb, "conversations", "alice_bob", "messages", "msg1"), {
          deletedForUsers: ["mallory"],
        })
      );

      // Allows valid delete-for-me by participant (Alice)
      await assertSucceeds(
        updateDoc(doc(aliceDb, "conversations", "alice_bob", "messages", "msg1"), {
          deletedForUsers: ["alice"],
        })
      );

      // Allows valid receiver read receipt update by Bob
      await assertSucceeds(
        updateDoc(doc(bobDb, "conversations", "alice_bob", "messages", "msg1"), {
          isRead: true,
          isDelivered: true,
          seen: true,
          seenAt: Date.now(),
          status: "READ",
        })
      );

      // Allows valid sender unsend by Alice, but blocks arbitrary text edit
      await assertFails(
        updateDoc(doc(aliceDb, "conversations", "alice_bob", "messages", "msg1"), {
          messageText: "Tampered text",
        })
      );
      await assertSucceeds(
        updateDoc(doc(aliceDb, "conversations", "alice_bob", "messages", "msg1"), {
          isUnsent: true,
          messageText: "This message was unsent",
          text: "This message was unsent",
        })
      );
    });
  });

  // ===========================================================================
  // 7. CALLS & WEBRTC SIGNALING VALIDATION
  // ===========================================================================
  describe("7. Calls & WebRTC Signaling Validation", () => {
    test("Rejects call creation without a valid match or when blocked, validates status transitions, and enforces signaling schema & deletion rules", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // 1. Call creation WITHOUT a match is rejected
      await assertFails(
        setDoc(doc(aliceDb, "calls", "call_unmatched"), {
          callId: "call_unmatched",
          callerId: "alice",
          receiverId: "bob",
          callType: "VIDEO_CALL",
          status: "RINGING",
          createdAt: Date.now(),
        })
      );

      // Seed mutual match between Alice and Bob
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "matches", "alice_bob"), {
          matchId: "alice_bob",
          participantIds: ["alice", "bob"],
        });
      });

      // 2. Call creation WITH a match and both approved succeeds
      await assertSucceeds(
        setDoc(doc(aliceDb, "calls", "call_1"), {
          callId: "call_1",
          callerId: "alice",
          receiverId: "bob",
          callType: "VIDEO_CALL",
          status: "RINGING",
          createdAt: Date.now(),
        })
      );

      // 3. Caller (Alice) CANNOT self-accept her own outgoing call (RINGING -> ACCEPTED is receiver-only)
      await assertFails(
        updateDoc(doc(aliceDb, "calls", "call_1"), {
          status: "ACCEPTED",
        })
      );

      // 4. Signaling payload validation: offer with arbitrary extra field or wrong type is rejected
      await assertFails(
        setDoc(doc(aliceDb, "calls", "call_1", "offer", "data"), {
          type: "offer",
          sdp: "v=0...",
          senderId: "alice",
          injectedField: "malicious",
        })
      );

      // Valid offer by caller (Alice) and valid answer by receiver (Bob) succeed
      await assertSucceeds(
        setDoc(doc(aliceDb, "calls", "call_1", "offer", "data"), {
          type: "offer",
          sdp: "v=0...",
          senderId: "alice",
          createdAt: Date.now(),
        })
      );
      await assertSucceeds(
        setDoc(doc(bobDb, "calls", "call_1", "answer", "data"), {
          type: "answer",
          sdp: "v=0...",
          senderId: "bob",
          createdAt: Date.now(),
        })
      );

      // 5. Unauthorized client deletion of signaling documents is denied
      await assertFails(deleteDoc(doc(aliceDb, "calls", "call_1", "offer", "data")));
      await assertFails(deleteDoc(doc(bobDb, "calls", "call_1", "answer", "data")));

      // 6. Receiver (Bob) transitions call from RINGING -> ACCEPTED -> ENDED
      await assertSucceeds(
        updateDoc(doc(bobDb, "calls", "call_1"), {
          status: "ACCEPTED",
          answer: "v=0...",
          answeredAt: Date.now(),
        })
      );
      await assertSucceeds(
        updateDoc(doc(aliceDb, "calls", "call_1"), {
          status: "ENDED",
          endedBy: "alice",
          endedAt: Date.now(),
        })
      );

      // 7. Terminal call (ENDED) cannot be transitioned back to RINGING or ACCEPTED
      await assertFails(
        updateDoc(doc(aliceDb, "calls", "call_1"), {
          status: "RINGING",
        })
      );
    });
  });

  // ===========================================================================
  // 8. NOTIFICATIONS DIRECT-WRITE BYPASS PREVENTION (FOURTH PASS)
  // ===========================================================================
  describe("8. Notifications Direct-Write Bypass Prevention & Recipient Controls", () => {
    test("Denies all direct client creation on /notifications/{notifId} and /users/{userId}/notifications/{notifId}, while allowing recipient read/isRead update/delete", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // Even with a server-recorded like, direct client creation on /notifications and /users/{uid}/notifications is denied
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "likes", "alice_bob"), {
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        });
      });

      await assertFails(
        setDoc(doc(aliceDb, "notifications", "n_direct_1"), {
          id: "n_direct_1",
          userId: "bob",
          senderId: "alice",
          fromUserId: "alice",
          type: "LIKE",
          title: "New Like!",
          body: "Alice liked your profile",
          isRead: false,
          createdAt: Date.now(),
        })
      );

      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "notifications", "n_direct_2"), {
          id: "n_direct_2",
          userId: "bob",
          senderId: "alice",
          fromUserId: "alice",
          type: "LIKE",
          title: "New Like!",
          body: "Alice liked your profile",
          isRead: false,
          createdAt: Date.now(),
        })
      );

      // Seed server-dispatched notifications and verify recipient read, isRead update, and delete
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        const serverNotif = {
          id: "n_server_1",
          userId: "bob",
          receiverId: "bob",
          senderId: "alice",
          fromUserId: "alice",
          type: "LIKE",
          title: "New Like!",
          body: "Alice liked your profile",
          isRead: false,
          serverVerified: true,
          createdAt: Date.now(),
        };
        await setDoc(doc(db, "notifications", "n_server_1"), serverNotif);
        await setDoc(doc(db, "users", "bob", "notifications", "n_server_1"), serverNotif);
      });

      // Recipient (Bob) can read, mark isRead=true, and delete; non-recipient (Alice) cannot
      await assertSucceeds(getDoc(doc(bobDb, "notifications", "n_server_1")));
      await assertSucceeds(getDoc(doc(bobDb, "users", "bob", "notifications", "n_server_1")));
      await assertFails(getDoc(doc(aliceDb, "notifications", "n_server_1")));
      await assertFails(getDoc(doc(aliceDb, "users", "bob", "notifications", "n_server_1")));

      // Recipient cannot mutate title/body on update, only isRead boolean
      await assertFails(
        updateDoc(doc(bobDb, "notifications", "n_server_1"), {
          isRead: true,
          title: "Tampered Title",
        })
      );
      await assertSucceeds(
        updateDoc(doc(bobDb, "notifications", "n_server_1"), {
          isRead: true,
        })
      );
      await assertSucceeds(
        updateDoc(doc(bobDb, "users", "bob", "notifications", "n_server_1"), {
          isRead: true,
        })
      );
      await assertSucceeds(deleteDoc(doc(bobDb, "notifications", "n_server_1")));
      await assertSucceeds(deleteDoc(doc(bobDb, "users", "bob", "notifications", "n_server_1")));
    });
  });

  // ===========================================================================
  // 9. REPORTS, PHOTO VERIFICATION, ADMIN LOGS & SYSTEM LOCKS
  // ===========================================================================
  describe("9. Reports, Photo Verifications, Admin Logs & System Locks", () => {
    test("Denies client writes to admin_logs and system_locks, denies client report updates/deletes, and validates photo_verifications", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const adminClientDb = getAdminClientDb();

      // Even Admin client cannot write directly to admin_logs or system_locks from client SDK
      await assertFails(
        setDoc(doc(adminClientDb, "admin_logs", "log_fake"), {
          adminId: "admin_user",
          action: "FAKE_LOG",
        })
      );
      await assertFails(
        setDoc(doc(adminClientDb, "system_locks", "admin_bootstrap"), {
          bootstrapped: false,
        })
      );

      // Alice creates a valid report; neither Alice nor Admin client can update/delete it from client SDK
      await assertSucceeds(
        setDoc(doc(aliceDb, "reports", "rep_1"), {
          reportId: "rep_1",
          reporterId: "alice",
          reportedUserId: "bob",
          reason: "Harassment",
          status: "PENDING",
          isResolved: false,
          createdAt: Date.now(),
        })
      );
      await assertFails(updateDoc(doc(adminClientDb, "reports", "rep_1"), { isResolved: true }));
      await assertFails(deleteDoc(doc(adminClientDb, "reports", "rep_1")));

      // Photo verification requires HTTPS URL and Pending status
      await assertSucceeds(
        setDoc(doc(aliceDb, "photo_verifications", "alice"), {
          userId: "alice",
          userName: "Alice",
          photoUrl: "https://firebasestorage.googleapis.com/v0/b/zivox-430e7/o/selfie.jpg",
          status: "Pending",
          submittedAt: Date.now(),
        })
      );
      await assertFails(
        updateDoc(doc(aliceDb, "photo_verifications", "alice"), {
          status: "Approved",
        })
      );

      // Rewarded Ad SSV sessions (/rewarded_ad_sessions/{sessionId}) & quota locks (/system_locks/reward_quota_*):
      // 100% server-managed (no client create, update, or delete), owner read-only on existing session
      const bobDb = getDb("bob");
      const ssvSessionId = "ssv_111111111111111111111111111111111111111111111111";
      const quotaLockId = "reward_quota_alice_2026-11-10";

      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "system_locks", quotaLockId), {
          userId: "alice",
          date: "2026-11-10",
          claimsCount: 5,
          reservedCount: 0,
          reservedSessions: {},
        });
      });

      // Neither Alice nor Admin client can read, modify, or delete reward_quota system_locks from client SDK
      await assertFails(getDoc(doc(aliceDb, "system_locks", quotaLockId)));
      await assertFails(updateDoc(doc(aliceDb, "system_locks", quotaLockId), { claimsCount: 0 }));
      await assertFails(deleteDoc(doc(aliceDb, "system_locks", quotaLockId)));
      await assertFails(deleteDoc(doc(adminClientDb, "system_locks", quotaLockId)));

      // Probing a non-existent session ID from client SDK is denied
      await assertFails(getDoc(doc(aliceDb, "rewarded_ad_sessions", ssvSessionId)));

      await assertFails(
        setDoc(doc(aliceDb, "rewarded_ad_sessions", ssvSessionId), {
          sessionId: ssvSessionId,
          userId: "alice",
          purpose: "SWIPES",
          status: "GRANTED",
        })
      );

      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(doc(ctx.firestore(), "rewarded_ad_sessions", ssvSessionId), {
          sessionId: ssvSessionId,
          userId: "alice",
          purpose: "SWIPES",
          status: "PENDING",
          createdAt: Date.now(),
          expiresAt: Date.now() + 900000,
        });
      });

      await assertSucceeds(getDoc(doc(aliceDb, "rewarded_ad_sessions", ssvSessionId)));
      await assertFails(getDoc(doc(bobDb, "rewarded_ad_sessions", ssvSessionId)));
      await assertFails(
        updateDoc(doc(aliceDb, "rewarded_ad_sessions", ssvSessionId), {
          status: "GRANTED",
        })
      );
      await assertFails(
        updateDoc(doc(adminClientDb, "rewarded_ad_sessions", ssvSessionId), {
          status: "GRANTED",
        })
      );
      await assertFails(deleteDoc(doc(aliceDb, "rewarded_ad_sessions", ssvSessionId)));
    });
  });

  // ===========================================================================
  // 10. PHASE 2 & PHASE 3 REMEDIATION: WHO_LIKED_ME ENTITLEMENT & ADMIN WRITE BYPASS BLOCKING
  // ===========================================================================
  describe("10. Who Liked Me Entitlement Gating & Client-Side Admin Bypass Prevention", () => {
    test("Restricts likes_received and target-side likes reads to active server-verified Premium or active whoLikedMeEndTime, and blocks client unlock timestamp tampering", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // Server writes a like from Alice to Bob
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, "likes", "alice_bob"), {
          userId: "alice",
          targetUserId: "bob",
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        });
        await setDoc(doc(db, "users", "alice", "likes", "bob"), {
          userId: "alice",
          targetUserId: "bob",
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        });
        await setDoc(doc(db, "users", "bob", "likes_received", "alice"), {
          userId: "alice",
          targetUserId: "bob",
          fromUid: "alice",
          toUid: "bob",
          timestamp: Date.now(),
        });
      });

      // Sender (Alice) can always read her own outgoing like
      await assertSucceeds(getDoc(doc(aliceDb, "likes", "alice_bob")));
      await assertSucceeds(getDoc(doc(aliceDb, "users", "alice", "likes", "bob")));

      // Target (Bob) is NOT Premium and has NO whoLikedMeEndTime -> denied reading incoming likes
      await assertFails(getDoc(doc(bobDb, "users", "bob", "likes_received", "alice")));
      await assertFails(getDoc(doc(bobDb, "likes", "alice_bob")));
      await assertFails(getDoc(doc(bobDb, "users", "alice", "likes", "bob")));

      // Bob cannot self-set whoLikedMeEndTime, rewindEndTime, passportEndTime, advancedFiltersEndTime, or callDurationEndTime
      await assertFails(
        updateDoc(doc(bobDb, "users", "bob"), {
          whoLikedMeEndTime: Date.now() + 1800000,
        })
      );
      await assertFails(
        updateDoc(doc(bobDb, "users", "bob"), {
          rewindEndTime: Date.now() + 1800000,
        })
      );
      await assertFails(
        updateDoc(doc(bobDb, "users", "bob"), {
          passportEndTime: Date.now() + 1800000,
        })
      );

      // Server grants Bob an active SSV whoLikedMeEndTime window -> Bob can now read likes_received
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await updateDoc(doc(ctx.firestore(), "users", "bob"), {
          whoLikedMeEndTime: Date.now() + 1800000,
        });
      });
      await assertSucceeds(getDoc(doc(bobDb, "users", "bob", "likes_received", "alice")));
      await assertSucceeds(getDoc(doc(bobDb, "likes", "alice_bob")));

      // When whoLikedMeEndTime expires and Bob has no active Premium -> Bob is denied again
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await updateDoc(doc(ctx.firestore(), "users", "bob"), {
          whoLikedMeEndTime: 1000,
        });
      });
      await assertFails(getDoc(doc(bobDb, "users", "bob", "likes_received", "alice")));

      // When Bob has active server-confirmed Premium (isPremium: true + private/details.premiumExpiryDate in future) -> Bob can read likes_received
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await updateDoc(doc(ctx.firestore(), "users", "bob"), {
          isPremium: true,
          premiumStatus: true,
        });
        await setDoc(
          doc(ctx.firestore(), "users", "bob", "private", "details"),
          {
            userId: "bob",
            premiumExpiryDate: Date.now() + 86400000,
          },
          { merge: true }
        );
      });
      await assertSucceeds(getDoc(doc(bobDb, "users", "bob", "likes_received", "alice")));
    });

    test("Blocks direct client-side admin mutations on /users/{uid}, /users/{uid}/private/details, /broadcasts, and /blacklists so admin actions must use audited Cloud Functions", async () => {
      await seedApprovedUsers("alice", "bob");
      const adminClientDb = getAdminClientDb("admin_user");

      // Admin client cannot directly mutate /users/alice or /users/alice/private/details from client SDK (must use Cloud Functions)
      await assertFails(
        updateDoc(doc(adminClientDb, "users", "alice"), {
          isBanned: true,
          bannedReason: "Bypassed Cloud Function",
        })
      );
      await assertFails(
        updateDoc(doc(adminClientDb, "users", "alice"), {
          isPremium: true,
          premiumStatus: true,
        })
      );
      await assertFails(deleteDoc(doc(adminClientDb, "users", "alice")));
      await assertFails(
        updateDoc(doc(adminClientDb, "users", "alice", "private", "details"), {
          premiumExpiryDate: Date.now() + 86400000,
        })
      );
      await assertFails(deleteDoc(doc(adminClientDb, "users", "alice", "private", "details")));

      // Admin client cannot directly write to /broadcasts or /blacklists from client SDK
      await assertFails(
        setDoc(doc(adminClientDb, "broadcasts", "b_direct"), {
          id: "b_direct",
          title: "Bypass",
          message: "Bypass",
        })
      );
      await assertFails(
        setDoc(doc(adminClientDb, "blacklists", "bl_direct"), {
          id: "bl_direct",
          type: "Email",
          value: "bad@example.com",
        })
      );
    });
  });

  // ===========================================================================
  // 11. MATANG CONNECT PREMIUM: PROFILE VISITORS, WHO LIKED ME & ENTITLEMENT GATING
  // ===========================================================================
  describe("11. Matang Connect Premium — Profile Visitors, Who Liked Me & Expiry Enforcement", () => {
    function listCollection(db, ...segments) {
      return db.collection(segments.join("/")).get();
    }

    test("Free users cannot read their own or another user's profile_visitors or profile_likes, while non-blocked visitors/likers can write public records", async () => {
      await seedApprovedUsers("alice", "bob");
      const anonDb = getDb(null);
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // Unauthenticated user cannot read or write
      await assertFails(listCollection(anonDb, "users", "bob", "profile_visitors"));
      await assertFails(listCollection(anonDb, "users", "bob", "profile_likes"));
      await assertFails(
        setDoc(doc(anonDb, "users", "bob", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "bob",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "",
          visitedAt: Date.now(),
        })
      );

      // Alice (active user) can record a visit & profile like on Bob
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "bob", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "bob",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "https://example.com/alice.jpg",
          visitedAt: Date.now(),
        })
      );
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "bob", "profile_likes", "alice"), {
          likerId: "alice",
          targetUserId: "bob",
          likerName: "Alice",
          likerUsername: "alice",
          likerPhotoUrl: "https://example.com/alice.jpg",
          likerCity: "Pune",
          createdAt: Date.now(),
        })
      );
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "alice", "sent_profile_likes", "bob"), {
          likerId: "alice",
          targetUserId: "bob",
          createdAt: Date.now(),
        })
      );

      // Bob is FREE -> denied reading incoming profile_visitors & profile_likes (both get & list)
      await assertFails(getDoc(doc(bobDb, "users", "bob", "profile_visitors", "alice")));
      await assertFails(listCollection(bobDb, "users", "bob", "profile_visitors"));
      await assertFails(getDoc(doc(bobDb, "users", "bob", "profile_likes", "alice")));
      await assertFails(listCollection(bobDb, "users", "bob", "profile_likes"));

      // Alice (even as sender/visitor) cannot list or read Bob's profile_visitors or profile_likes
      await assertFails(listCollection(aliceDb, "users", "bob", "profile_visitors"));
      await assertFails(getDoc(doc(aliceDb, "users", "bob", "profile_visitors", "alice")));
      await assertFails(listCollection(aliceDb, "users", "bob", "profile_likes"));
      await assertFails(getDoc(doc(aliceDb, "users", "bob", "profile_likes", "alice")));

      // Bob cannot read Alice's sent_profile_likes
      await assertFails(getDoc(doc(bobDb, "users", "alice", "sent_profile_likes", "bob")));
      await assertSucceeds(getDoc(doc(aliceDb, "users", "alice", "sent_profile_likes", "bob")));
    });

    test("Active server-verified Premium allows owner to read profile_visitors & profile_likes; expired Premium fails closed", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "bob", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "bob",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "",
          visitedAt: Date.now(),
        })
      );
      await assertSucceeds(
        setDoc(doc(aliceDb, "users", "bob", "profile_likes", "alice"), {
          likerId: "alice",
          targetUserId: "bob",
          likerName: "Alice",
          likerUsername: "alice",
          likerPhotoUrl: "",
          likerCity: "Mumbai",
          createdAt: Date.now(),
        })
      );

      // Grant server-verified active Premium to Bob (future expiry)
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await updateDoc(doc(db, "users", "bob"), {
          isPremium: true,
          premiumStatus: true,
          premiumType: "MATANG_PREMIUM",
        });
        await setDoc(
          doc(db, "users", "bob", "private", "details"),
          {
            userId: "bob",
            premiumExpiryDate: Date.now() + 86400000,
          },
          { merge: true }
        );
      });

      // Active Premium Bob can read his own visitors & likes, and cannot read Alice's visitors/likes
      await assertSucceeds(getDoc(doc(bobDb, "users", "bob", "profile_visitors", "alice")));
      await assertSucceeds(listCollection(bobDb, "users", "bob", "profile_visitors"));
      await assertSucceeds(getDoc(doc(bobDb, "users", "bob", "profile_likes", "alice")));
      await assertSucceeds(listCollection(bobDb, "users", "bob", "profile_likes"));
      await assertFails(listCollection(bobDb, "users", "alice", "profile_visitors"));
      await assertFails(listCollection(bobDb, "users", "alice", "profile_likes"));

      // Expire Bob's premiumExpiryDate even with isPremium=true -> denied immediately (fail-closed)
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(
          doc(db, "users", "bob", "private", "details"),
          {
            userId: "bob",
            premiumExpiryDate: Date.now() - 60000,
          },
          { merge: true }
        );
      });

      await assertFails(getDoc(doc(bobDb, "users", "bob", "profile_visitors", "alice")));
      await assertFails(listCollection(bobDb, "users", "bob", "profile_visitors"));
      await assertFails(getDoc(doc(bobDb, "users", "bob", "profile_likes", "alice")));
      await assertFails(listCollection(bobDb, "users", "bob", "profile_likes"));
    });

    test("Blocks self-visits, self-likes, blocked/banned users, private field leakage, and client-side Premium tampering", async () => {
      await seedApprovedUsers("alice", "bob");
      const aliceDb = getDb("alice");
      const bobDb = getDb("bob");

      // Self-visit & self-like denied
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "alice",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "",
          visitedAt: Date.now(),
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "alice", "profile_likes", "alice"), {
          likerId: "alice",
          targetUserId: "alice",
          likerName: "Alice",
          likerUsername: "alice",
          likerPhotoUrl: "",
          likerCity: "",
          createdAt: Date.now(),
        })
      );

      // Private field leakage rejected
      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "bob",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "",
          email: "alice@example.com",
          visitedAt: Date.now(),
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "profile_likes", "alice"), {
          likerId: "alice",
          targetUserId: "bob",
          likerName: "Alice",
          likerUsername: "alice",
          likerPhotoUrl: "",
          likerCity: "Pune",
          phoneNumber: "+919999999999",
          createdAt: Date.now(),
        })
      );

      // Client cannot self-grant Premium, expiry, purchaseToken, or subscriptions
      await assertFails(
        updateDoc(doc(bobDb, "users", "bob"), {
          isPremium: true,
          premiumStatus: true,
          premiumType: "MATANG_PREMIUM",
        })
      );
      await assertFails(
        setDoc(
          doc(bobDb, "users", "bob", "private", "details"),
          {
            userId: "bob",
            premiumExpiryDate: Date.now() + 86400000,
          },
          { merge: true }
        )
      );
      await assertFails(
        setDoc(
          doc(bobDb, "users", "bob", "private", "details"),
          {
            userId: "bob",
            purchaseToken: "fake_token_123",
          },
          { merge: true }
        )
      );
      await assertFails(
        setDoc(doc(bobDb, "users", "bob", "subscriptions", "MATANG_PREMIUM"), {
          productId: "sparkmeet_premium",
          status: "ACTIVE",
        })
      );

      // Bob blocks Alice via hiddenUsers -> Alice cannot write visit or profile like
      await assertSucceeds(
        setDoc(doc(bobDb, "users", "bob", "hiddenUsers", "alice"), {
          blockedAt: Date.now(),
          reason: "Blocked",
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "bob",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "",
          visitedAt: Date.now(),
        })
      );
      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "profile_likes", "alice"), {
          likerId: "alice",
          targetUserId: "bob",
          likerName: "Alice",
          likerUsername: "alice",
          likerPhotoUrl: "",
          likerCity: "Pune",
          createdAt: Date.now(),
        })
      );

      // Banned user cannot record visits or likes
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await updateDoc(doc(ctx.firestore(), "users", "alice"), { isBanned: true });
        await deleteDoc(doc(ctx.firestore(), "users", "bob", "hiddenUsers", "alice"));
      });
      await assertFails(
        setDoc(doc(aliceDb, "users", "bob", "profile_visitors", "alice"), {
          visitorId: "alice",
          targetUserId: "bob",
          visitorName: "Alice",
          visitorUsername: "alice",
          visitorPhotoUrl: "",
          visitedAt: Date.now(),
        })
      );
    });
  });
});


