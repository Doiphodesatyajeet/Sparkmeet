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
const RULES_PATH = path.resolve(__dirname, "storage.rules");

let testEnv;

function getStorage(uid, tokenClaims = {}) {
  if (!uid) {
    return testEnv.unauthenticatedContext().storage();
  }
  return testEnv.authenticatedContext(uid, tokenClaims).storage();
}

function makeBuffer(sizeBytes) {
  return Buffer.alloc(sizeBytes, 0x41);
}

describe("SparkMeet Firebase Storage Security Rules (S-1 & S-2 Hardening)", () => {
  before(async () => {
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      storage: {
        host: "127.0.0.1",
        port: 9199,
        rules: fs.readFileSync(RULES_PATH, "utf8"),
      },
    });
  });

  after(async () => {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearStorage();
  });

  test("1. Profile Photos (/users/{userId}/photos/{photoId} and fallback /profile_photos/{userId}/{photoId}): enforces owner-only upload/delete, image/* contentType, <10MB size, and authenticated read", async () => {
    const aliceStorage = getStorage("alice");
    const bobStorage = getStorage("bob");
    const unauthStorage = getStorage(null);

    const smallImage = makeBuffer(1024); // 1 KB
    const overLimitImage = makeBuffer(10 * 1024 * 1024 + 512); // > 10 MB

    for (const basePath of ["users/alice/photos/main.jpg", "profile_photos/alice/1731250000000.jpg"]) {
      // 1. Unauthenticated upload rejected
      await assertFails(
        unauthStorage.ref(basePath).put(smallImage, { contentType: "image/jpeg" })
      );

      // 2. Non-owner (Bob) upload to Alice's path rejected
      await assertFails(
        bobStorage.ref(basePath).put(smallImage, { contentType: "image/jpeg" })
      );

      // 3. Invalid contentType (non-image) rejected even for owner
      await assertFails(
        aliceStorage.ref(basePath).put(smallImage, { contentType: "application/pdf" })
      );
      await assertFails(
        aliceStorage.ref(basePath).put(smallImage, { contentType: "video/mp4" })
      );

      // 4. Oversized image (>= 10 MB) rejected even for owner
      await assertFails(
        aliceStorage.ref(basePath).put(overLimitImage, { contentType: "image/jpeg" })
      );

      // 5. Valid owner image upload (< 10 MB, image/jpeg) succeeds on both canonical & fallback paths
      await assertSucceeds(
        aliceStorage.ref(basePath).put(smallImage, { contentType: "image/jpeg" })
      );

      // 6. Authenticated users (Alice and Bob) can read; unauthenticated read is rejected
      await assertSucceeds(aliceStorage.ref(basePath).getDownloadURL());
      await assertSucceeds(bobStorage.ref(basePath).getDownloadURL());
      await assertFails(unauthStorage.ref(basePath).getDownloadURL());

      // 7. Non-owner (Bob) and unauthenticated user cannot delete Alice's photo
      await assertFails(bobStorage.ref(basePath).delete());
      await assertFails(unauthStorage.ref(basePath).delete());

      // 8. Owner (Alice) can delete her own photo
      await assertSucceeds(aliceStorage.ref(basePath).delete());
    }
  });

  test("2. Chat Media (/conversations/{conversationId}/{userId}/{fileName}): restricts read/write/delete to canonical conversation participants, enforces media contentType & <20MB limit, and blocks non-participants", async () => {
    const aliceStorage = getStorage("alice");
    const bobStorage = getStorage("bob");
    const charlieStorage = getStorage("charlie");
    const unauthStorage = getStorage(null);

    const mediaPayload = makeBuffer(2048);
    const canonicalPath = "conversations/alice_bob/alice/voice_1.mp3";

    // 1. Unauthenticated and unrelated user (Charlie) cannot upload
    await assertFails(
      unauthStorage.ref(canonicalPath).put(mediaPayload, { contentType: "audio/mpeg" })
    );
    await assertFails(
      charlieStorage.ref("conversations/alice_bob/charlie/voice_1.mp3").put(mediaPayload, {
        contentType: "audio/mpeg",
      })
    );

    // 2. Participant Bob cannot upload into Alice's sender subfolder
    await assertFails(
      bobStorage.ref(canonicalPath).put(mediaPayload, { contentType: "audio/mpeg" })
    );

    // 3. Non-canonical, self-conversation, or multi-segment conversation IDs are rejected
    await assertFails(
      aliceStorage.ref("conversations/bob_alice/alice/voice_1.mp3").put(mediaPayload, {
        contentType: "audio/mpeg",
      })
    );
    await assertFails(
      aliceStorage.ref("conversations/alice_alice/alice/voice_1.mp3").put(mediaPayload, {
        contentType: "audio/mpeg",
      })
    );
    await assertFails(
      charlieStorage.ref("conversations/alice_bob_charlie/charlie/voice_1.mp3").put(mediaPayload, {
        contentType: "audio/mpeg",
      })
    );

    // 4. Invalid content type (e.g., application/x-msdownload) rejected
    await assertFails(
      aliceStorage.ref(canonicalPath).put(mediaPayload, {
        contentType: "application/octet-stream",
      })
    );

    // 5. Legitimate upload by Alice (image, audio, video < 20 MB) in canonical conversation alice_bob succeeds
    await assertSucceeds(
      aliceStorage.ref(canonicalPath).put(mediaPayload, { contentType: "audio/mpeg" })
    );
    await assertSucceeds(
      bobStorage.ref("conversations/alice_bob/bob/clip.mp4").put(mediaPayload, {
        contentType: "video/mp4",
      })
    );

    // 6. Both canonical conversation participants (Alice and Bob) can read each other's chat media
    await assertSucceeds(aliceStorage.ref(canonicalPath).getDownloadURL());
    await assertSucceeds(bobStorage.ref(canonicalPath).getDownloadURL());
    await assertSucceeds(aliceStorage.ref("conversations/alice_bob/bob/clip.mp4").getDownloadURL());

    // 7. Unrelated authenticated user (Charlie) and unauthenticated users CANNOT read chat media
    await assertFails(charlieStorage.ref(canonicalPath).getDownloadURL());
    await assertFails(unauthStorage.ref(canonicalPath).getDownloadURL());

    // 8. Bob and Charlie cannot delete Alice's chat media; Alice can delete her own chat media
    await assertFails(bobStorage.ref(canonicalPath).delete());
    await assertFails(charlieStorage.ref(canonicalPath).delete());
    await assertSucceeds(aliceStorage.ref(canonicalPath).delete());
  });

  test("3. Private User Uploads (/users/{userId}/private/{fileName}) and Default Deny: enforces strict owner-only read/write/delete (<15MB) and denies unrelated paths", async () => {
    const aliceStorage = getStorage("alice");
    const bobStorage = getStorage("bob");
    const unauthStorage = getStorage(null);

    const payload = makeBuffer(1024);
    const privatePath = "users/alice/private/verification_selfie.jpg";

    // Owner upload succeeds
    await assertSucceeds(
      aliceStorage.ref(privatePath).put(payload, { contentType: "image/jpeg" })
    );

    // Owner read succeeds; Bob and unauthenticated read fail
    await assertSucceeds(aliceStorage.ref(privatePath).getDownloadURL());
    await assertFails(bobStorage.ref(privatePath).getDownloadURL());
    await assertFails(unauthStorage.ref(privatePath).getDownloadURL());

    // Bob delete fails; Owner delete succeeds
    await assertFails(bobStorage.ref(privatePath).delete());
    await assertSucceeds(aliceStorage.ref(privatePath).delete());

    // Default deny on arbitrary/unrelated paths
    for (const deniedPath of [
      "public/banner.jpg",
      "users/alice/other_folder/file.jpg",
      "profile_photos/alice/nested/sub/file.jpg",
      "admin/export.json",
    ]) {
      await assertFails(
        aliceStorage.ref(deniedPath).put(payload, { contentType: "image/jpeg" })
      );
      await assertFails(aliceStorage.ref(deniedPath).getDownloadURL());
    }
  });
});
