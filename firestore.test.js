const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_reader_01";
const BOB_UID = "bob_reader_02";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validProfilePayload(uid, now = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    language: "bn",
    readingTheme: "DARK",
    pageFlipStyle: "CURL_3D",
    brightness: 0.85,
    keepScreenOn: true,
    createdAt: now,
    updatedAt: now,
  };
}

function validBookPayload(uid, now = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    title: "গীতাঞ্জলি - Gitanjali",
    author: "Rabindranath Tagore",
    fileName: "gitanjali.pdf",
    fileUri: "content://com.android.providers.downloads.documents/document/42",
    localCacheName: "book_gitanjali.pdf",
    totalPages: 24,
    currentPage: 0,
    progressPercent: 4.16,
    readingTimeSeconds: 0,
    bookmarkedPages: [],
    coverTintIndex: 2,
    languageTag: "bilingual",
    favorite: false,
    finished: false,
    lastOpenedAt: now,
    createdAt: now,
    updatedAt: now,
  };
}

function validAnnotationPayload(uid, bookId, now = new Date(Date.now() - 2000)) {
  return {
    userId: uid,
    bookId,
    pageIndex: 3,
    annotationType: "HIGHLIGHT",
    colorHex: "#F5C542",
    text: "অসাধারণ একটি পঙক্তি — Beautiful line",
    anchorX: 0.12,
    anchorY: 0.34,
    width: 0.65,
    height: 0.08,
    strokeWidth: 4.0,
    strokeCoords: [],
    createdAt: now,
    updatedAt: now,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set(validProfilePayload(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("books").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .get()
  );
});

test("ReaderProfile: owner create & partial update succeed; shadow fields, future timestamps & cross-user fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validProfilePayload(ALICE_UID, past))
  );
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());

  // Partial update of theme and language succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      language: "en",
      readingTheme: "AMOLED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Immutable createdAt mutation fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Shadow field injection fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Tampered future timestamp fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      language: "bn",
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Cross-user read/write fails
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      language: "en",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Listing users collection is forbidden
  await assertFails(aliceDb.collection("users").get());
});

test("ReadingBook: owner CRUD, progress updates, bookmarks & empty subcollection list succeed; invalid payloads fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 10000);

  // Listing empty subcollection succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("books").get()
  );

  // Create valid book (NO @DocumentId `id` field)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .set(validBookPayload(ALICE_UID, past))
  );

  // Progress update action succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .update({
        currentPage: 5,
        progressPercent: 25.0,
        readingTimeSeconds: 180,
        finished: false,
        lastOpenedAt: new Date(Date.now() - 1000),
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Bookmark toggle action succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .update({
        bookmarkedPages: [2, 5],
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Metadata edit action succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .update({
        favorite: true,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Reject currentPage >= totalPages
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .update({
        currentPage: 24,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Reject redundant `id` key on create
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_bad_id")
      .set({
        id: "book_bad_id",
        ...validBookPayload(ALICE_UID, past),
      })
  );

  // Reject cross-user access
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("books").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .delete()
  );

  // Owner delete succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_gitanjali")
      .delete()
  );
});

test("PdfAnnotation: requires existing parent book, supports NOTE/HIGHLIGHT/INK, blocks orphans & cross-user", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 10000);

  // Orphan annotation without parent book fails
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("missing_book")
      .collection("annotations")
      .doc("ann_1")
      .set(validAnnotationPayload(ALICE_UID, "missing_book", past))
  );

  // Create parent book first
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .set(validBookPayload(ALICE_UID, past))
  );

  // Create highlight annotation succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .doc("ann_hl_1")
      .set(validAnnotationPayload(ALICE_UID, "book_1", past))
  );

  // Create freehand ink stroke annotation succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .doc("ann_ink_1")
      .set({
        ...validAnnotationPayload(ALICE_UID, "book_1", past),
        annotationType: "INK",
        colorHex: "#E09F3E",
        text: "",
        strokeWidth: 3.5,
        strokeCoords: [0.1, 0.2, 0.15, 0.25, 0.2, 0.22],
      })
  );

  // Update note text & color succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .doc("ann_hl_1")
      .update({
        text: "Updated Bangla & English note — আপডেট নোট",
        colorHex: "#6EC6FF",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Mutating immutable annotationType fails
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .doc("ann_hl_1")
      .update({
        annotationType: "NOTE",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Invalid hex color fails
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .doc("ann_hl_1")
      .update({
        colorHex: "not-a-hex",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // List annotations by owner succeeds; cross-user fails
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .get()
  );

  // Owner delete succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("books")
      .doc("book_1")
      .collection("annotations")
      .doc("ann_hl_1")
      .delete()
  );
});
