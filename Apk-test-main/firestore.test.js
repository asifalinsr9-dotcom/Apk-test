const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ADMIN_EMAIL = "asifalinsr9@gmail.com";
const ADMIN_UID = "admin_uid_1";
const ALICE_UID = "alice_uid_1";
const BOB_UID = "bob_uid_2";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function adminDb() {
  return testEnv
    .authenticatedContext(ADMIN_UID, {
      email: ADMIN_EMAIL,
      email_verified: true,
    })
    .firestore();
}

function spoofedAdminDb() {
  return testEnv
    .authenticatedContext("spoof_uid", {
      email: ADMIN_EMAIL,
      email_verified: false,
    })
    .firestore();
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

test("Unauthenticated users cannot read or write licenses", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("licenses").doc("PP-1111-2222").get());
  await assertFails(unauth.collection("licenses").get());
  await assertFails(
    unauth.collection("licenses").doc("PP-1111-2222").set({
      label: "Free",
      status: "active",
      boundDeviceId: "",
      boundDeviceName: "",
      boundUid: "",
      boundEmail: "",
      maxDevices: 1,
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Verified admin can create, list, reset device lock, disable, and delete licenses", async () => {
  const db = adminDb();
  const ts = new Date(Date.now() - 2000);

  await assertSucceeds(
    db.collection("licenses").doc("PP-ABCD-1234").set({
      label: "Client Ali",
      status: "active",
      boundDeviceId: "",
      boundDeviceName: "",
      boundUid: "",
      boundEmail: "",
      maxDevices: 1,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertSucceeds(db.collection("licenses").get());

  await assertSucceeds(
    db.collection("licenses").doc("PP-ABCD-1234").update({
      status: "disabled",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(
    db.collection("licenses").doc("PP-ABCD-1234").update({
      status: "active",
      boundDeviceId: "",
      boundDeviceName: "",
      boundUid: "",
      boundEmail: "",
      updatedAt: new Date(Date.now() - 200),
    })
  );

  await assertSucceeds(db.collection("licenses").doc("PP-ABCD-1234").delete());
});

test("Spoofed unverified admin email and regular users cannot create/list/delete keys", async () => {
  await assertFails(spoofedAdminDb().collection("licenses").get());
  await assertFails(
    spoofedAdminDb().collection("licenses").doc("PP-FAKE-9999").set({
      label: "Spoof",
      status: "active",
      boundDeviceId: "",
      boundDeviceName: "",
      boundUid: "",
      boundEmail: "",
      maxDevices: 1,
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  await assertFails(aliceDb.collection("licenses").get());
});

test("Single-device activation locks key permanently to 1st device & blocks 2nd device or 2nd user", async () => {
  const created = new Date(Date.now() - 10000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("licenses").doc("PP-LOCK-2026").set({
      label: "VIP",
      status: "active",
      boundDeviceId: "",
      boundDeviceName: "",
      boundUid: "",
      boundEmail: "",
      maxDevices: 1,
      createdAt: created,
      updatedAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID, { email: "bob@example.com", email_verified: true }).firestore();

  // Alice activates on Device 1
  await assertSucceeds(
    aliceDb.collection("licenses").doc("PP-LOCK-2026").update({
      boundDeviceId: "dev_hash_one_99",
      boundDeviceName: "Pixel 8",
      boundUid: ALICE_UID,
      boundEmail: "alice@example.com",
      lastSeenAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Alice can send heartbeat keeping the SAME boundDeviceId
  await assertSucceeds(
    aliceDb.collection("licenses").doc("PP-LOCK-2026").update({
      lastSeenAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Alice CANNOT overwrite boundDeviceId to move key to a 2nd phone
  await assertFails(
    aliceDb.collection("licenses").doc("PP-LOCK-2026").update({
      boundDeviceId: "dev_hash_second_phone",
      lastSeenAt: new Date(Date.now() - 200),
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Alice CANNOT mutate status or inject ghost fields
  await assertFails(
    aliceDb.collection("licenses").doc("PP-LOCK-2026").update({
      status: "disabled",
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Bob CANNOT read or hijack Alice's bound key
  await assertFails(bobDb.collection("licenses").doc("PP-LOCK-2026").get());
  await assertFails(
    bobDb.collection("licenses").doc("PP-LOCK-2026").update({
      boundDeviceId: "dev_hash_bob",
      boundUid: BOB_UID,
      lastSeenAt: new Date(Date.now() - 200),
      updatedAt: new Date(Date.now() - 200),
    })
  );
});

test("Disabled or expired keys cannot be claimed or refreshed by users", async () => {
  const past = new Date(Date.now() - 60000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("licenses").doc("PP-EXPIRED-1").set({
      label: "Trial",
      status: "active",
      boundDeviceId: "",
      boundDeviceName: "",
      boundUid: "",
      boundEmail: "",
      maxDevices: 1,
      expiresAt: past,
      createdAt: past,
      updatedAt: past,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  await assertFails(
    aliceDb.collection("licenses").doc("PP-EXPIRED-1").update({
      boundDeviceId: "dev_hash_one_99",
      boundDeviceName: "Pixel 8",
      boundUid: ALICE_UID,
      boundEmail: "alice@example.com",
      lastSeenAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
