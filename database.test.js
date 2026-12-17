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
const DATABASE_RULES_PATH = path.resolve(__dirname, "database.rules.json");

let testEnv;

function getRtdb(uid, tokenClaims = {}) {
  if (!uid) {
    return testEnv.unauthenticatedContext().database();
  }
  return testEnv.authenticatedContext(uid, tokenClaims).database();
}

describe("SparkMeet Realtime Database Security Rules (Phase 1 Hardening)", () => {
  before(async () => {
    const rules = fs.readFileSync(DATABASE_RULES_PATH, "utf8");
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      database: {
        rules,
        host: "127.0.0.1",
        port: 9000,
      },
    });
  });

  after(async () => {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearDatabase();
  });

  test("1. Root read and write are strictly denied for both unauthenticated and authenticated users", async () => {
    const unauthDb = getRtdb(null);
    const aliceDb = getRtdb("alice");

    await assertFails(unauthDb.ref("/").once("value"));
    await assertFails(aliceDb.ref("/").once("value"));
    await assertFails(unauthDb.ref("/").set({ pwned: true }));
    await assertFails(aliceDb.ref("/").set({ pwned: true }));

    // Obsolete paths (/likes, /matches, /user_matches, /messages, /conversations) are completely denied
    await assertFails(aliceDb.ref("likes/alice/bob").set({ liked: true }));
    await assertFails(aliceDb.ref("matches/alice_bob").set({ matchId: "alice_bob" }));
    await assertFails(aliceDb.ref("user_matches/alice/alice_bob").set(true));
    await assertFails(aliceDb.ref("messages/alice_bob/msg1").set({ text: "hello" }));
    await assertFails(aliceDb.ref("conversations/alice_bob").set({ lastMessage: "hello" }));
    await assertFails(aliceDb.ref("messages/alice_bob").once("value"));
  });

  test("2. /friend_access enforces owner-only grants, bilateral revocation, and denies third-party tampering", async () => {
    const unauthDb = getRtdb(null);
    const aliceDb = getRtdb("alice");
    const bobDb = getRtdb("bob");
    const charlieDb = getRtdb("charlie");

    // Unauthenticated or third-party access is denied
    await assertFails(unauthDb.ref("friend_access/alice/bob").once("value"));
    await assertFails(charlieDb.ref("friend_access/alice/bob").once("value"));
    await assertFails(charlieDb.ref("friend_access/alice").once("value"));

    // Bob cannot grant himself read access to Alice, and Alice cannot self-grant
    await assertFails(bobDb.ref("friend_access/alice/bob").set(true));
    await assertFails(aliceDb.ref("friend_access/alice/alice").set(true));

    // Only boolean true (or null removal) is accepted
    await assertFails(aliceDb.ref("friend_access/alice/bob").set(false));
    await assertFails(aliceDb.ref("friend_access/alice/bob").set("yes"));
    await assertFails(aliceDb.ref("friend_access/alice/bob").set({ granted: true }));

    // Alice grants Bob viewer access and reads her own grant list
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").set(true));
    await assertSucceeds(aliceDb.ref("friend_access/alice").once("value"));
    await assertSucceeds(bobDb.ref("friend_access/alice/bob").once("value"));

    // Bob cannot list all of Alice's granted friends
    await assertFails(bobDb.ref("friend_access/alice").once("value"));

    // Either Bob (viewer) or Alice (owner) can revoke the entry (e.g. unfriend/block)
    await assertSucceeds(bobDb.ref("friend_access/alice/bob").remove());
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").set(true));
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").remove());
  });

  test("3. /status/$uid enforces owner-only writes, two-way friend-only reads, revocation, and schema validation", async () => {
    const unauthDb = getRtdb(null);
    const aliceDb = getRtdb("alice");
    const bobDb = getRtdb("bob");
    const charlieDb = getRtdb("charlie");

    // Alice and Bob write their own valid presence objects
    await assertSucceeds(
      aliceDb.ref("status/alice").set({
        isOnline: true,
        online: true,
        lastSeen: Date.now(),
      })
    );
    await assertSucceeds(
      bobDb.ref("status/bob").set({
        isOnline: true,
        online: true,
        lastSeen: Date.now(),
      })
    );

    // Owner can read own status without friend_access
    await assertSucceeds(aliceDb.ref("status/alice").once("value"));

    // Unauthenticated user and non-friend cannot read Alice's status
    await assertFails(unauthDb.ref("status/alice").once("value"));
    await assertFails(bobDb.ref("status/alice").once("value"));
    await assertFails(charlieDb.ref("status/alice").once("value"));

    // One-sided grant (Alice -> Bob only) is NOT enough for Bob to read Alice
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").set(true));
    await assertFails(bobDb.ref("status/alice").once("value"));

    // Mutual two-way grant unlocks bilateral presence reads (while Charlie remains blocked)
    await assertSucceeds(bobDb.ref("friend_access/bob/alice").set(true));
    await assertSucceeds(bobDb.ref("status/alice").once("value"));
    await assertSucceeds(aliceDb.ref("status/bob").once("value"));
    await assertFails(charlieDb.ref("status/alice").once("value"));

    // Unfriend or block revoking one or both grants immediately cuts off presence reads
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").remove());
    await assertSucceeds(aliceDb.ref("friend_access/bob/alice").remove());
    await assertFails(bobDb.ref("status/alice").once("value"));
    await assertFails(aliceDb.ref("status/bob").once("value"));

    // Neither Alice nor Bob can dump the entire /status parent node
    await assertFails(aliceDb.ref("status").once("value"));
    await assertFails(bobDb.ref("status").once("value"));

    // Bob cannot overwrite or delete Alice's presence status
    await assertFails(
      bobDb.ref("status/alice").set({
        isOnline: false,
        online: false,
        lastSeen: Date.now(),
      })
    );
    await assertFails(bobDb.ref("status/alice").remove());

    // Alice cannot delete her status node or inject arbitrary private fields
    await assertFails(aliceDb.ref("status/alice").remove());
    await assertFails(
      aliceDb.ref("status/alice").set({
        isOnline: true,
        online: true,
        lastSeen: Date.now(),
        secretField: "leaked",
      })
    );
  });

  test("4. /typing/$conversationId/$uid restricts read/write strictly to mutually connected conversation participants", async () => {
    const aliceDb = getRtdb("alice");
    const bobDb = getRtdb("bob");
    const charlieDb = getRtdb("charlie");

    // Non-friends (even with valid conversationId format) cannot write or read typing state
    await assertFails(aliceDb.ref("typing/alice_bob/alice").set(true));
    await assertFails(bobDb.ref("typing/alice_bob/alice").once("value"));

    // One-sided grant is still insufficient for typing read/write
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").set(true));
    await assertFails(aliceDb.ref("typing/alice_bob/alice").set(true));
    await assertFails(bobDb.ref("typing/alice_bob/alice").once("value"));

    // Mutual two-way friend_access enables typing writes (boolean or { isTyping: boolean }) and partner reads
    await assertSucceeds(bobDb.ref("friend_access/bob/alice").set(true));
    await assertSucceeds(aliceDb.ref("typing/alice_bob/alice").set(true));
    await assertSucceeds(aliceDb.ref("typing/alice_bob/alice").set({ isTyping: false }));

    // Bob can read Alice's typing state in alice_bob and write his own typing state
    await assertSucceeds(bobDb.ref("typing/alice_bob/alice").once("value"));
    await assertSucceeds(bobDb.ref("typing/alice_bob/bob").set(true));

    // Bob cannot spoof Alice's typing node in alice_bob
    await assertFails(bobDb.ref("typing/alice_bob/alice").set(false));

    // Even if Charlie is mutual friends with Alice, Charlie cannot read or write inside alice_bob
    await assertSucceeds(aliceDb.ref("friend_access/alice/charlie").set(true));
    await assertSucceeds(charlieDb.ref("friend_access/charlie/alice").set(true));
    await assertFails(charlieDb.ref("typing/alice_bob/alice").once("value"));
    await assertFails(charlieDb.ref("typing/alice_bob/bob").once("value"));
    await assertFails(charlieDb.ref("typing/alice_bob/charlie").set(true));
    await assertFails(charlieDb.ref("typing/alice_bob/alice").set(true));

    // Charlie cannot forge multi-segment conversation IDs containing his UID (e.g. charlie_alice_bob or alice_bob_charlie)
    await assertFails(charlieDb.ref("typing/charlie_alice_bob/charlie").set(true));
    await assertFails(charlieDb.ref("typing/charlie_alice_bob/alice").once("value"));
    await assertFails(charlieDb.ref("typing/alice_bob_charlie/charlie").set(true));
    await assertFails(charlieDb.ref("typing/alice_bob_charlie/bob").once("value"));

    // Malformed conversation IDs (empty segments, double underscores, or self-conversation alice_alice) are rejected
    await assertFails(aliceDb.ref("typing/alice_/alice").set(true));
    await assertFails(aliceDb.ref("typing/_alice/alice").set(true));
    await assertFails(aliceDb.ref("typing/alice__bob/alice").set(true));
    await assertFails(aliceDb.ref("typing/alice_alice/alice").set(true));
    await assertFails(aliceDb.ref("typing/alice_alice/alice").once("value"));

    // After unfriend/block revokes friend_access, Bob loses read access & Alice cannot set active typing,
    // while Alice can still clear/remove her own stale typing node cleanly
    await assertSucceeds(aliceDb.ref("friend_access/alice/bob").remove());
    await assertSucceeds(aliceDb.ref("friend_access/bob/alice").remove());
    await assertFails(bobDb.ref("typing/alice_bob/alice").once("value"));
    await assertFails(aliceDb.ref("typing/alice_bob/alice").set(true));
    await assertSucceeds(aliceDb.ref("typing/alice_bob/alice").remove());
  });

  test("4. /calls/$callId restricts read/write to callerId and receiverId, validates data + newData, and blocks deletion", async () => {
    const aliceDb = getRtdb("alice");
    const bobDb = getRtdb("bob");
    const charlieDb = getRtdb("charlie");
    const callId = "call_alice_bob_1";

    // Charlie cannot create a call impersonating Alice as callerId
    await assertFails(
      charlieDb.ref(`calls/${callId}`).set({
        callId,
        callerId: "alice",
        receiverId: "bob",
        status: "RINGING",
      })
    );

    // Alice cannot create a self-call (callerId === receiverId)
    await assertFails(
      aliceDb.ref(`calls/${callId}`).set({
        callId,
        callerId: "alice",
        receiverId: "alice",
        status: "RINGING",
      })
    );

    // Alice creates a legitimate call to Bob
    await assertSucceeds(
      aliceDb.ref(`calls/${callId}`).set({
        callId,
        callerId: "alice",
        receiverId: "bob",
        status: "RINGING",
        offer: "sdp_offer_1",
      })
    );

    // Both Alice (caller) and Bob (receiver) can read the call
    await assertSucceeds(aliceDb.ref(`calls/${callId}`).once("value"));
    await assertSucceeds(bobDb.ref(`calls/${callId}`).once("value"));

    // Charlie (third party) is denied read access to the call and denied listing /calls
    await assertFails(charlieDb.ref(`calls/${callId}`).once("value"));
    await assertFails(charlieDb.ref("calls").once("value"));
    await assertFails(aliceDb.ref("calls").once("value"));

    // Bob (receiver) can update call signaling state (e.g., answer / status) as long as callerId and receiverId remain unchanged
    await assertSucceeds(
      bobDb.ref(`calls/${callId}`).update({
        status: "ACCEPTED",
        answer: "sdp_answer_1",
      })
    );

    // Neither Bob nor Alice can mutate callerId or receiverId on an existing call
    await assertFails(
      bobDb.ref(`calls/${callId}`).update({
        callerId: "bob",
      })
    );
    await assertFails(
      aliceDb.ref(`calls/${callId}`).update({
        receiverId: "charlie",
      })
    );

    // Charlie cannot modify or delete Alice & Bob's call
    await assertFails(
      charlieDb.ref(`calls/${callId}`).update({
        status: "ENDED",
      })
    );
    await assertFails(charlieDb.ref(`calls/${callId}`).remove());

    // Even participants cannot delete the call document (must transition status to ENDED instead)
    await assertFails(aliceDb.ref(`calls/${callId}`).remove());
    await assertFails(bobDb.ref(`calls/${callId}`).remove());
  });
});
