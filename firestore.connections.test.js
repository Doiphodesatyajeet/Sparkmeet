const { test, describe, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require("@firebase/rules-unit-testing");

const PROJECT_ID = "zivox-430e7";
const RULES_PATH = path.resolve(__dirname, "firestore.rules");

let testEnv;

function dbFor(uid, claims = {}) {
  if (!uid) return testEnv.unauthenticatedContext().firestore();
  return testEnv.authenticatedContext(uid, claims).firestore();
}

async function seedUsers(...uids) {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    for (const uid of uids) {
      await db.doc(`users/${uid}`).set({
        userId: uid,
        uid,
        name: `User ${uid}`,
        age: 24,
        gender: "Women",
        role: "user",
        isAdmin: false,
        isVerified: true,
        isBanned: false,
        isSuspended: false,
        isPremium: false,
      });
    }
  });
}

describe("SparkMeet Minimal Security & UX Fixes — Firestore Rules Verification", () => {
  before(async () => {
    const rules = fs.readFileSync(RULES_PATH, "utf8");
    const [host, portStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        rules,
        host,
        port: parseInt(portStr, 10),
      },
    });
  });

  after(async () => {
    if (testEnv) await testEnv.cleanup();
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  test("Connections: prevents unilateral creation and requires valid pending incoming request accepted by recipient in atomic batch", async () => {
    await seedUsers("alice", "bob", "charlie");
    const aliceDb = dbFor("alice");
    const bobDb = dbFor("bob");
    const charlieDb = dbFor("charlie");

    // 1. Direct connection create with no friend request fails
    await assertFails(
      aliceDb.doc("connections/alice_bob").set({
        connectionId: "alice_bob",
        users: ["alice", "bob"],
        user1Id: "alice",
        user2Id: "bob",
        connectedAt: Date.now(),
        lastInteractionAt: Date.now(),
        source: "friend_request",
      })
    );

    // 2. Alice sends valid pending friend_request to Bob
    await assertSucceeds(
      aliceDb.doc("friend_requests/alice_bob").set({
        requestId: "alice_bob",
        senderId: "alice",
        senderName: "Alice",
        senderPhotoUrl: "",
        senderCity: "Mumbai",
        receiverId: "bob",
        receiverName: "Bob",
        receiverPhotoUrl: "",
        status: "pending",
        note: "Super Like",
        createdAt: Date.now(),
        updatedAt: Date.now(),
      })
    );

    // 3. Sender (Alice) CANNOT create connections/alice_bob unilaterally even while batch-updating her own outgoing request
    const senderSelfAcceptBatch = aliceDb.batch();
    senderSelfAcceptBatch.update(aliceDb.doc("friend_requests/alice_bob"), { status: "accepted", updatedAt: Date.now() });
    senderSelfAcceptBatch.set(aliceDb.doc("connections/alice_bob"), {
      connectionId: "alice_bob",
      users: ["alice", "bob"],
      user1Id: "alice",
      user2Id: "bob",
      connectedAt: Date.now(),
      lastInteractionAt: Date.now(),
      source: "friend_request",
    });
    await assertFails(senderSelfAcceptBatch.commit());

    // 4. Third party (Charlie) cannot create connections/alice_bob
    await assertFails(
      charlieDb.doc("connections/alice_bob").set({
        connectionId: "alice_bob",
        users: ["alice", "bob"],
        user1Id: "alice",
        user2Id: "bob",
        connectedAt: Date.now(),
      })
    );

    // 5. Recipient (Bob) cannot create connections/alice_bob without updating friend_requests/alice_bob to accepted
    await assertFails(
      bobDb.doc("connections/alice_bob").set({
        connectionId: "alice_bob",
        users: ["alice", "bob"],
        user1Id: "alice",
        user2Id: "bob",
        connectedAt: Date.now(),
      })
    );

    // 6. Non-canonical ID (bob_alice) fails even with batch accept
    const nonCanonicalBatch = bobDb.batch();
    nonCanonicalBatch.update(bobDb.doc("friend_requests/alice_bob"), { status: "accepted", updatedAt: Date.now() });
    nonCanonicalBatch.set(bobDb.doc("connections/bob_alice"), {
      connectionId: "bob_alice",
      users: ["alice", "bob"],
      user1Id: "alice",
      user2Id: "bob",
      connectedAt: Date.now(),
    });
    await assertFails(nonCanonicalBatch.commit());

    // 7. Legitimate recipient (Bob) batch accept (mirroring ConnectionRepository.acceptFriendRequest) succeeds
    const validAcceptBatch = bobDb.batch();
    validAcceptBatch.update(bobDb.doc("friend_requests/alice_bob"), {
      status: "accepted",
      updatedAt: Date.now(),
    });
    validAcceptBatch.set(bobDb.doc("connections/alice_bob"), {
      connectionId: "alice_bob",
      users: ["alice", "bob"],
      user1Id: "alice",
      user2Id: "bob",
      connectedAt: Date.now(),
      lastInteractionAt: Date.now(),
      source: "friend_request",
    });
    validAcceptBatch.delete(bobDb.doc("friend_requests/bob_alice"));
    await assertSucceeds(validAcceptBatch.commit());
  });

  test("Friend requests: enforces deterministic ID, active users, block checks, no self-requests, and prevents reverting accepted requests", async () => {
    await seedUsers("alice", "bob", "bannedUser");
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.firestore().doc("users/bannedUser").update({ isBanned: true });
    });

    const aliceDb = dbFor("alice");
    const bobDb = dbFor("bob");
    const bannedDb = dbFor("bannedUser");

    // Self-request rejected
    await assertFails(
      aliceDb.doc("friend_requests/alice_alice").set({
        requestId: "alice_alice",
        senderId: "alice",
        receiverId: "alice",
        status: "pending",
      })
    );

    // Non-deterministic doc ID rejected
    await assertFails(
      aliceDb.doc("friend_requests/custom_id_123").set({
        requestId: "custom_id_123",
        senderId: "alice",
        receiverId: "bob",
        status: "pending",
      })
    );

    // Inactive / banned user rejected
    await assertFails(
      bannedDb.doc("friend_requests/bannedUser_bob").set({
        requestId: "bannedUser_bob",
        senderId: "bannedUser",
        receiverId: "bob",
        status: "pending",
      })
    );

    // Blocked pair rejected
    await assertSucceeds(
      bobDb.doc("users/bob/hiddenUsers/alice").set({ blockedAt: Date.now(), reason: "Blocked" })
    );
    await assertFails(
      aliceDb.doc("friend_requests/alice_bob").set({
        requestId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        status: "pending",
      })
    );
    await assertSucceeds(bobDb.doc("users/bob/hiddenUsers/alice").delete());

    // Valid request -> Bob accepts -> Alice CANNOT revert 'accepted' back to 'pending'
    await assertSucceeds(
      aliceDb.doc("friend_requests/alice_bob").set({
        requestId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        status: "pending",
      })
    );
    const acceptBatch = bobDb.batch();
    acceptBatch.update(bobDb.doc("friend_requests/alice_bob"), { status: "accepted", updatedAt: Date.now() });
    acceptBatch.set(bobDb.doc("connections/alice_bob"), {
      connectionId: "alice_bob",
      users: ["alice", "bob"],
      user1Id: "alice",
      user2Id: "bob",
      connectedAt: Date.now(),
      lastInteractionAt: Date.now(),
    });
    await assertSucceeds(acceptBatch.commit());

    await assertFails(
      aliceDb.doc("friend_requests/alice_bob").update({ status: "pending" })
    );
    await assertFails(
      bobDb.doc("friend_requests/alice_bob").update({ status: "declined" })
    );

    // Cannot create duplicate friend_request while connected
    await assertFails(
      bobDb.doc("friend_requests/bob_alice").set({
        requestId: "bob_alice",
        senderId: "bob",
        receiverId: "alice",
        status: "pending",
      })
    );
  });

  test("Conversations & Messages: require mutual connection (or legacy match) and no block, while preserving list query with unmatched history", async () => {
    await seedUsers("alice", "bob", "charlie", "legacy_partner");
    const aliceDb = dbFor("alice");
    const bobDb = dbFor("bob");
    const charlieDb = dbFor("charlie");
    const legacyDb = dbFor("legacy_partner");

    // Seed:
    // - alice_bob connected via connections
    // - alice_legacy_partner connected via legacy matches
    // - alice_charlie previously chatted (unmatched now: connection deleted, conversation + messages preserved)
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await db.doc("connections/alice_bob").set({
        connectionId: "alice_bob",
        users: ["alice", "bob"],
        user1Id: "alice",
        user2Id: "bob",
      });
      await db.doc("matches/alice_legacy_partner").set({
        matchId: "alice_legacy_partner",
        participantIds: ["alice", "legacy_partner"],
      });
      await db.doc("conversations/alice_charlie").set({
        conversationId: "alice_charlie",
        participantIds: ["alice", "charlie"],
        lastMessage: "Old unmatched message",
        lastMessageTime: Date.now() - 10000,
      });
      await db.doc("conversations/alice_charlie/messages/m_old").set({
        messageId: "m_old",
        conversationId: "alice_charlie",
        senderId: "alice",
        receiverId: "charlie",
        messageText: "Old message",
        timestamp: Date.now() - 10000,
        isRead: false,
      });
    });

    // 1. Non-connected Charlie cannot create conversation or read/send messages
    await assertFails(
      charlieDb.doc("conversations/bob_charlie").set({
        conversationId: "bob_charlie",
        participantIds: ["bob", "charlie"],
      })
    );
    await assertFails(charlieDb.doc("conversations/alice_charlie").get());
    await assertFails(
      charlieDb.collection("conversations/alice_charlie/messages").orderBy("timestamp").limit(150).get()
    );
    await assertFails(
      charlieDb.doc("conversations/alice_charlie/messages/m_new").set({
        messageId: "m_new",
        conversationId: "alice_charlie",
        senderId: "charlie",
        receiverId: "alice",
        messageText: "Bypass attempt",
        timestamp: Date.now(),
      })
    );
    await assertFails(
      charlieDb.doc("conversations/alice_charlie/messages/m_old").update({ isRead: true })
    );
    await assertFails(
      charlieDb.doc("conversations/alice_charlie").update({ lastMessage: "Hijacked" })
    );

    // 2. Connected Alice & Bob CAN create/read/update conversation, while direct client message creation is denied (Worker-only)
    await assertSucceeds(
      aliceDb.doc("conversations/alice_bob").set({
        conversationId: "alice_bob",
        participantIds: ["alice", "bob"],
        participants: ["alice", "bob"],
        lastMessage: "Hey Bob!",
        lastMessageTime: Date.now(),
      })
    );
    await assertFails(
      aliceDb.doc("conversations/alice_bob/messages/m1").set({
        messageId: "m1",
        conversationId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        messageText: "Hey Bob!",
        type: "TEXT",
        timestamp: Date.now(),
        isRead: false,
      })
    );
    // Worker creates server-verified message
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.firestore().doc("conversations/alice_bob/messages/m1").set({
        messageId: "m1",
        conversationId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        messageText: "Hey Bob!",
        type: "TEXT",
        timestamp: Date.now(),
        isRead: false,
      });
    });
    await assertSucceeds(
      bobDb.collection("conversations/alice_bob/messages").orderBy("timestamp").limit(150).get()
    );
    await assertSucceeds(
      bobDb.doc("conversations/alice_bob/messages/m1").update({ isRead: true })
    );
    await assertSucceeds(
      bobDb.doc("conversations/alice_bob").update({ "unreadCounts.bob": 0 })
    );

    // 2b. Client batch attempt to directly create a message MUST fail (quota bypass protection)
    const sendBatch = aliceDb.batch();
    sendBatch.set(aliceDb.doc("conversations/alice_bob/messages/m2_batch"), {
      messageId: "m2_batch",
      conversationId: "alice_bob",
      senderId: "alice",
      receiverId: "bob",
      messageText: "Batch bypass attempt",
      type: "TEXT",
      timestamp: Date.now(),
      isRead: false,
    });
    sendBatch.set(
      aliceDb.doc("conversations/alice_bob"),
      {
        conversationId: "alice_bob",
        participantIds: ["alice", "bob"],
        participants: ["alice", "bob"],
        lastMessage: "Batch bypass attempt",
        lastMessageSenderId: "alice",
        lastMessageTime: Date.now(),
      },
      { merge: true }
    );
    await assertFails(sendBatch.commit());

    // 3. Legacy match partner CAN create/read conversation and read Worker-seeded messages
    await assertSucceeds(
      legacyDb.doc("conversations/alice_legacy_partner").set({
        conversationId: "alice_legacy_partner",
        participantIds: ["alice", "legacy_partner"],
        lastMessage: "Legacy match hello",
      })
    );
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.firestore().doc("conversations/alice_legacy_partner/messages/m_leg").set({
        messageId: "m_leg",
        conversationId: "alice_legacy_partner",
        senderId: "legacy_partner",
        receiverId: "alice",
        messageText: "Legacy match hello",
        timestamp: Date.now(),
      });
    });
    await assertSucceeds(
      aliceDb.collection("conversations/alice_legacy_partner/messages").get()
    );

    // 4. Alice's inbox query (whereArrayContains participantIds) still works even when unmatched alice_charlie doc exists
    const inboxSnap = await assertSucceeds(
      aliceDb.collection("conversations").where("participantIds", "array-contains", "alice").get()
    );
    assert.ok(inboxSnap.size >= 2);

    // 5. Blocking a connected partner immediately denies conversation get/update and message read/write
    await assertSucceeds(
      bobDb.doc("blocks/bob_alice").set({
        blockerId: "bob",
        blockedUserId: "alice",
        createdAt: Date.now(),
      })
    );
    await assertFails(aliceDb.doc("conversations/alice_bob").get());
    await assertFails(
      aliceDb.collection("conversations/alice_bob/messages").orderBy("timestamp").limit(150).get()
    );
    await assertFails(
      aliceDb.doc("conversations/alice_bob/messages/m2").set({
        messageId: "m2",
        conversationId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        messageText: "Blocked send",
        timestamp: Date.now(),
      })
    );
  });

  test("User creation & update: blocks privilege self-grants (isPremium, premiumStatus, premiumType, isVerified, verificationStatus, role, isAdmin, counters) and enforces owner-only delete", async () => {
    const newDb = dbFor("charlie");
    const adminDb = dbFor("admin_user", { admin: true, role: "admin" });

    const baseCreate = {
      userId: "charlie",
      uid: "charlie",
      name: "Charlie",
      firstName: "Charlie",
      displayName: "Charlie",
      username: "charlie",
      photoUrl: "https://cdn.example.com/charlie.jpg",
      photoURL: "https://cdn.example.com/charlie.jpg",
      profileImage: "https://cdn.example.com/charlie.jpg",
      photoUrls: ["https://cdn.example.com/charlie.jpg"],
      lookingFor: "Friendship",
      relationshipGoal: "Friendship",
      interestedIn: "",
      onboardingStep: 0,
      onboardingCompleted: false,
      profileCompleted: false,
      isProfileComplete: false,
      createdAt: Date.now(),
      lastLogin: Date.now(),
      updatedAt: Date.now(),
    };

    for (const privPatch of [
      { isPremium: true },
      { premiumStatus: true },
      { premiumType: "GOLD" },
      { isVerified: true },
      { verificationStatus: "approved" },
      { role: "admin" },
      { isAdmin: true },
      { connectionsCount: 5 },
      { postsCount: 10 },
      { isBanned: true },
      { isSuspended: true },
    ]) {
      await assertFails(newDb.doc("users/charlie").set({ ...baseCreate, ...privPatch }));
    }

    // Legitimate AuthRepository-style initial user creation succeeds
    await assertSucceeds(
      newDb.doc("users/charlie").set({
        ...baseCreate,
        role: "user",
        isAdmin: false,
        isVerified: false,
        verificationStatus: "not_submitted",
        isBanned: false,
        isSuspended: false,
        isPremium: false,
        premiumStatus: false,
        premiumType: "",
      })
    );

    // Update tampering rejected
    for (const privUpdate of [
      { isPremium: true },
      { premiumStatus: true },
      { premiumType: "MATANG_PREMIUM" },
      { isVerified: true },
      { verificationStatus: "approved" },
      { role: "admin" },
      { isAdmin: true },
      { connectionsCount: 99 },
      { postsCount: 99 },
    ]) {
      await assertFails(newDb.doc("users/charlie").update(privUpdate));
    }

    // Profile validation: bio > 1000, non-HTTPS photoUrl/photoUrls, >9 photoUrls rejected
    await assertFails(newDb.doc("users/charlie").update({ bio: "a".repeat(1001) }));
    await assertFails(newDb.doc("users/charlie").update({ aboutMe: "a".repeat(1001) }));
    await assertFails(newDb.doc("users/charlie").update({ photoUrl: "http://insecure.example.com/a.jpg" }));
    await assertFails(newDb.doc("users/charlie").update({ profileImage: "ftp://bad.example.com/a.jpg" }));
    await assertFails(newDb.doc("users/charlie").update({ photoUrls: ["http://insecure.example.com/a.jpg"] }));
    await assertFails(
      newDb.doc("users/charlie").update({
        photoUrls: Array.from({ length: 10 }, (_, i) => `https://cdn.example.com/${i}.jpg`),
      })
    );

    // Valid profile update with empty photoUrl (clearPhoto) or HTTPS URL succeeds
    await assertSucceeds(
      newDb.doc("users/charlie").update({
        bio: "Coffee & trails",
        aboutMe: "Coffee & trails",
        photoUrl: "",
        photoURL: "",
        profileImage: "",
        photoUrls: [],
      })
    );

    // Client-side user/private delete: admin and third parties denied; owner allowed
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.firestore().doc("users/charlie/private/details").set({
        userId: "charlie",
        birthDate: "1998-07-14",
      });
    });
    await assertFails(adminDb.doc("users/charlie").delete());
    await assertFails(adminDb.doc("users/charlie/private/details").delete());
    await assertFails(dbFor("alice").doc("users/charlie").delete());
    await assertSucceeds(newDb.doc("users/charlie/private/details").delete());
    await assertSucceeds(newDb.doc("users/charlie").delete());
  });

  test("Age & DOB rules: preserves Step 1 onboarding and EditProfile DOB edit/clear while rejecting under-18, >120, invalid calendar dates, and age spoofing", async () => {
    const aliceDb = dbFor("alice");

    // Step 1 onboarding (UserRepository.saveOnboardingStepProgress Step 1 NAME): age: 0, onboardingCompleted: false succeeds
    await assertSucceeds(
      aliceDb.doc("users/alice").set({
        userId: "alice",
        uid: "alice",
        name: "Alice",
        age: 0,
        onboardingStep: 1,
        onboardingCompleted: false,
        profileCompleted: false,
        isProfileComplete: false,
      })
    );

    // Step 2 (BIRTH_DATE): invalid dates & under-18 / over-120 rejected in private/details
    for (const badDob of ["2000-02-31", "2001-02-29", "1999-04-31", "2012-01-01", "1890-01-01"]) {
      await assertFails(
        aliceDb.doc("users/alice/private/details").set({
          userId: "alice",
          birthDate: badDob,
        })
      );
    }

    // Valid adult DOB saved in private/details
    await assertSucceeds(
      aliceDb.doc("users/alice/private/details").set({
        userId: "alice",
        birthDate: "2000-05-15",
      })
    );

    // Completing onboarding with mismatched spoofed age (e.g. 40) or under-18 age (17) fails
    await assertFails(
      aliceDb.doc("users/alice").update({
        age: 17,
        onboardingStep: 9,
        onboardingCompleted: true,
        profileCompleted: true,
        isProfileComplete: true,
      })
    );
    await assertFails(
      aliceDb.doc("users/alice").update({
        age: 40,
        onboardingStep: 9,
        onboardingCompleted: true,
        profileCompleted: true,
        isProfileComplete: true,
      })
    );

    // Completing onboarding with matching adult age (26) succeeds
    await assertSucceeds(
      aliceDb.doc("users/alice").update({
        age: 26,
        onboardingStep: 9,
        onboardingCompleted: true,
        profileCompleted: true,
        isProfileComplete: true,
      })
    );

    // EditProfileScreen: adult user can edit DOB to another valid 18+ date, or clear DOB fields (FieldValue.delete)
    await assertSucceeds(
      aliceDb.doc("users/alice").set(
        {
          userId: "alice",
          uid: "alice",
          age: 27,
          onboardingCompleted: true,
          profileCompleted: true,
          isProfileComplete: true,
        },
        { merge: true }
      )
    );
    await assertSucceeds(
      aliceDb.doc("users/alice/private/details").set(
        {
          userId: "alice",
          birthDate: "1999-05-15",
        },
        { merge: true }
      )
    );
    const FieldValue = aliceDb.app.firebase.firestore.FieldValue;
    await assertSucceeds(
      aliceDb.doc("users/alice/private/details").set(
        {
          birthDate: FieldValue.delete(),
          birthday: FieldValue.delete(),
          dateOfBirth: FieldValue.delete(),
          updatedAt: Date.now(),
        },
        { merge: true }
      )
    );

    // Age > 120 rejected even after onboarding completion
    await assertFails(aliceDb.doc("users/alice").update({ age: 121 }));
  });

  test("Conversation & message integrity: pins participants/unreadCounts, restricts message updates to receiver receipts, exact sender unsend, and participant deleteForMe", async () => {
    await seedUsers("alice", "bob", "charlie");
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await db.doc("connections/alice_bob").set({
        connectionId: "alice_bob",
        users: ["alice", "bob"],
        user1Id: "alice",
        user2Id: "bob",
      });
    });

    const aliceDb = dbFor("alice");
    const bobDb = dbFor("bob");

    // Rejects unauthorized participant in unreadCounts on create
    await assertFails(
      aliceDb.doc("conversations/alice_bob").set({
        conversationId: "alice_bob",
        participantIds: ["alice", "bob"],
        participants: ["alice", "bob"],
        unreadCounts: { alice: 0, charlie: 1 },
      })
    );

    // Valid conversation create
    await assertSucceeds(
      aliceDb.doc("conversations/alice_bob").set({
        conversationId: "alice_bob",
        participantIds: ["alice", "bob"],
        participants: ["alice", "bob"],
        user1Id: "alice",
        user2Id: "bob",
        lastMessage: "",
        lastMessageTime: Date.now(),
        lastSenderId: "",
        unreadCounts: { alice: 0, bob: 0 },
      })
    );

    // Cannot inject unauthorized UID into unreadCounts or mutate user1Id/participantIds on update
    await assertFails(
      aliceDb.doc("conversations/alice_bob").update({
        "unreadCounts.charlie": 5,
      })
    );
    await assertFails(
      aliceDb.doc("conversations/alice_bob").update({
        user1Id: "charlie",
      })
    );

    // Worker creates server-verified message; direct client create fails
    await assertFails(
      aliceDb.doc("conversations/alice_bob/messages/m_direct_deny").set({
        messageId: "m_direct_deny",
        conversationId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        messageText: "Client bypass",
        text: "Client bypass",
        type: "TEXT",
        timestamp: Date.now(),
      })
    );
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.firestore().doc("conversations/alice_bob/messages/m1").set({
        messageId: "m1",
        conversationId: "alice_bob",
        senderId: "alice",
        receiverId: "bob",
        messageText: "Original text",
        text: "Original text",
        type: "TEXT",
        timestamp: Date.now(),
        isRead: false,
        seen: false,
        isUnsent: false,
        deletedForUsers: [],
      });
    });

    // Sender CANNOT mark own message read or edit messageText/mediaUrl/type/timestamp
    await assertFails(aliceDb.doc("conversations/alice_bob/messages/m1").update({ isRead: true }));
    await assertFails(
      aliceDb.doc("conversations/alice_bob/messages/m1").update({
        messageText: "Edited text",
        text: "Edited text",
      })
    );
    await assertFails(
      aliceDb.doc("conversations/alice_bob/messages/m1").update({
        mediaUrl: "https://evil.example.com/x.jpg",
      })
    );

    // Receiver CANNOT unsend sender's message or overwrite deletedForUsers with sender's UID
    await assertFails(
      bobDb.doc("conversations/alice_bob/messages/m1").update({
        isUnsent: true,
        messageText: "This message was unsent",
        text: "This message was unsent",
      })
    );
    await assertFails(
      bobDb.doc("conversations/alice_bob/messages/m1").update({
        deletedForUsers: ["alice"],
      })
    );

    // Receiver CAN mark read receipt; both can add themselves to deletedForUsers; sender CAN unsend with exact placeholder
    await assertSucceeds(
      bobDb.doc("conversations/alice_bob/messages/m1").update({
        isRead: true,
        seen: true,
        seenAt: Date.now(),
      })
    );
    const FieldValue = aliceDb.app.firebase.firestore.FieldValue;
    await assertSucceeds(
      bobDb.doc("conversations/alice_bob/messages/m1").update({
        deletedForUsers: FieldValue.arrayUnion("bob"),
      })
    );
    await assertSucceeds(
      aliceDb.doc("conversations/alice_bob/messages/m1").update({
        deletedForUsers: FieldValue.arrayUnion("alice"),
      })
    );
    // Cannot remove existing participant from deletedForUsers
    await assertFails(
      aliceDb.doc("conversations/alice_bob/messages/m1").update({
        deletedForUsers: ["alice"],
      })
    );
    await assertSucceeds(
      aliceDb.doc("conversations/alice_bob/messages/m1").update({
        isUnsent: true,
        messageText: "This message was unsent",
        text: "This message was unsent",
      })
    );
  });

  test("Posts, likes, comments, notifications, blocks & reports: validates transactions, schemas, active/block checks, and anti-probing", async () => {
    await seedUsers("alice", "bob", "charlie");
    const aliceDb = dbFor("alice");
    const bobDb = dbFor("bob");
    const charlieDb = dbFor("charlie");

    // 1. Posts & atomic like/comment transactions (FeedRepository)
    await assertSucceeds(
      aliceDb.doc("posts/post_1").set({
        postId: "post_1",
        authorId: "alice",
        authorName: "Alice",
        authorPhotoUrl: "https://cdn.example.com/a.jpg",
        caption: "Sunset walk",
        imageUrl: "https://cdn.example.com/p1.jpg",
        tags: ["Sunset"],
        likesCount: 0,
        commentsCount: 0,
        createdAt: Date.now(),
      })
    );

    // Rejects arbitrary likesCount inflation without matching likes/{uid}
    await assertFails(aliceDb.doc("posts/post_1").update({ likesCount: 50 }));

    // Atomic like +1 succeeds
    const likeBatch = bobDb.batch();
    likeBatch.set(bobDb.doc("posts/post_1/likes/bob"), { userId: "bob", createdAt: Date.now() });
    likeBatch.update(bobDb.doc("posts/post_1"), { likesCount: 1 });
    await assertSucceeds(likeBatch.commit());

    // Atomic comment +1 succeeds
    const cmtBatch = bobDb.batch();
    cmtBatch.set(bobDb.doc("posts/post_1/comments/c1"), {
      commentId: "c1",
      postId: "post_1",
      authorId: "bob",
      authorName: "Bob",
      authorPhotoUrl: "",
      text: "Great photo!",
      createdAt: Date.now(),
    });
    cmtBatch.update(bobDb.doc("posts/post_1"), { commentsCount: 1 });
    await assertSucceeds(cmtBatch.commit());

    // 2. Notifications (/notifications/{userId}/items/{notifId})
    // Self-notification & invalid type/actor spoof rejected
    await assertFails(
      aliceDb.doc("notifications/alice/items/n0").set({
        notificationId: "n0",
        userId: "alice",
        actorId: "alice",
        actorName: "Alice",
        actorPhotoUrl: "",
        type: "MESSAGE",
        title: "Self",
        body: "Self",
        targetId: "t",
        isRead: false,
        createdAt: Date.now(),
      })
    );
    await assertFails(
      bobDb.doc("notifications/alice/items/n_spoof").set({
        notificationId: "n_spoof",
        userId: "alice",
        actorId: "charlie",
        actorName: "Charlie",
        actorPhotoUrl: "",
        type: "MESSAGE",
        title: "Spoof",
        body: "Spoof",
        targetId: "alice_charlie",
        isRead: false,
        createdAt: Date.now(),
      })
    );
    // Valid notification by Bob -> Alice succeeds; only Alice can read or mark isRead
    await assertSucceeds(
      bobDb.doc("notifications/alice/items/n1").set({
        notificationId: "n1",
        userId: "alice",
        actorId: "bob",
        actorName: "Bob",
        actorPhotoUrl: "",
        type: "POST_LIKE",
        title: "Bob liked your post",
        body: "Sunset walk",
        targetId: "post_1",
        isRead: false,
        createdAt: Date.now(),
      })
    );
    await assertFails(charlieDb.doc("notifications/alice/items/n1").get());
    await assertSucceeds(aliceDb.doc("notifications/alice/items/n1").update({ isRead: true }));

    // 3. Blocks anti-probing + Reports integrity
    // Charlie cannot probe non-existent blocks/alice_bob
    await assertFails(charlieDb.doc("blocks/alice_bob").get());
    await assertFails(charlieDb.doc("blocks/alice_bob").delete());

    // Alice blocks Charlie -> Charlie cannot like/comment/notify Alice
    await assertSucceeds(
      aliceDb.doc("blocks/alice_charlie").set({
        blockerId: "alice",
        blockedUserId: "charlie",
        createdAt: Date.now(),
      })
    );
    await assertFails(
      charlieDb.doc("posts/post_1/likes/charlie").set({ userId: "charlie", createdAt: Date.now() })
    );
    await assertFails(
      charlieDb.doc("notifications/alice/items/n_blocked").set({
        notificationId: "n_blocked",
        userId: "alice",
        actorId: "charlie",
        actorName: "Charlie",
        actorPhotoUrl: "",
        type: "POST_LIKE",
        title: "Blocked",
        body: "Blocked",
        targetId: "post_1",
        isRead: false,
        createdAt: Date.now(),
      })
    );

    // Reports: rejects self-report and isResolved: true; accepts valid PENDING report
    await assertFails(
      aliceDb.doc("reports/r_self").set({
        reportId: "r_self",
        reporterId: "alice",
        reportedUserId: "alice",
        reason: "Spam",
        status: "PENDING",
        isResolved: false,
        createdAt: Date.now(),
      })
    );
    await assertFails(
      aliceDb.doc("reports/r_resolved").set({
        reportId: "r_resolved",
        reporterId: "alice",
        reportedUserId: "charlie",
        reason: "Spam",
        status: "RESOLVED",
        isResolved: true,
        createdAt: Date.now(),
      })
    );
    await assertSucceeds(
      aliceDb.doc("reports/r_valid").set({
        reportId: "r_valid",
        reporterId: "alice",
        reportedUserId: "charlie",
        reason: "Harassment",
        status: "PENDING",
        isResolved: false,
        createdAt: Date.now(),
      })
    );
  });
});

