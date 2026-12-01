const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_user_123";
const BOB_UID = "bob_user_456";
const RBAC_ADMIN_UID = "rbac_admin_user_001";
const INACTIVE_ADMIN_UID = "rbac_inactive_admin_002";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validUserSummary(uid, ts) {
  return {
    userId: uid,
    proxyCount: 3,
    updatedAt: ts,
  };
}

function validProxyPayload(ts) {
  return {
    name: "SG Fast Node",
    protocol: "SOCKS5",
    host: "103.10.10.5",
    port: 1080,
    authMethod: "USER_PASS",
    username: "user1",
    password: "secret",
    dnsMode: "CLOUDFLARE",
    customDns: "",
    enabled: true,
    sortOrder: 0,
    updatedAt: ts,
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

test("Unauthenticated users cannot read or write any collection including roles, sync_events, and app_config", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const ts = new Date(Date.now() - 2000);

  await assertFails(unauthDb.collection("users").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).set(validUserSummary(ALICE_UID, ts)));
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("proxies").get());
  await assertFails(unauthDb.collection("sync_events").get());
  await assertFails(unauthDb.collection("sync_events").doc("evt_1").set({ userId: ALICE_UID, createdAt: ts }));
  await assertFails(unauthDb.collection("roles").get());
  await assertFails(unauthDb.collection("roles").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("roles").doc(ALICE_UID).set({ role: "admin", active: true }));
  await assertFails(unauthDb.collection("app_config").doc("ads").get());
  await assertFails(unauthDb.collection("app_config").doc("ads").set({ ads_enabled: false }));
});

test("Authenticated user can sync minimal proxy data only, cannot write sync_events or bloated user fields", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("app_config").doc("ads").set({ ads_enabled: true });
    await db.collection("roles").doc(ALICE_UID).set({ role: "user", active: true });
    await db.collection("roles").doc(BOB_UID).set({ role: "admin", active: true });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  // Authenticated user can read /app_config/ads
  await assertSucceeds(aliceDb.collection("app_config").doc("ads").get());

  // Authenticated regular user CANNOT write /app_config/ads or read/write /roles
  await assertFails(aliceDb.collection("app_config").doc("ads").set({ ads_enabled: false }));
  await assertFails(aliceDb.collection("app_config").doc("ads").update({ ads_enabled: false }));
  await assertFails(aliceDb.collection("roles").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("roles").doc(BOB_UID).get());
  await assertFails(aliceDb.collection("roles").get());
  await assertFails(aliceDb.collection("roles").doc(ALICE_UID).set({ role: "admin", active: true }));
  await assertFails(aliceDb.collection("roles").doc(ALICE_UID).update({ role: "admin", active: true }));
  await assertFails(aliceDb.collection("roles").doc(ALICE_UID).delete());

  // Own minimal /users/{uid} and /users/{uid}/proxies/{proxyKey} work normally
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserSummary(ALICE_UID, created))
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      proxyCount: 5,
      updatedAt: updated,
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("proxies").doc("proxy_1").set(validProxyPayload(created))
  );

  // Bloated user/proxy telemetry or ghost fields are rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      proxyCount: 5,
      syncCount: 2,
      lastDeviceModel: "Pixel 8",
      updatedAt: updated,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("proxies").doc("proxy_2").set({
      ...validProxyPayload(updated),
      latencyMs: 42,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("sync_state").doc("preferences").set({
      themeMode: "DARK",
      languageTag: "vi",
    })
  );

  // sync_events is completely blocked
  await assertFails(
    aliceDb.collection("sync_events").doc("evt_alice_1").set({
      userId: ALICE_UID,
      uploadedProxies: 1,
      createdAt: updated,
    })
  );
  await assertFails(aliceDb.collection("sync_events").where("userId", "==", ALICE_UID).get());
});

test("Authenticated user can replace legacy bloated user/proxy documents with minimal schema", async () => {
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Legacy Alice",
      email: "alice@example.com",
      proxyCount: 1,
      workingProxyCount: 1,
      lastDeviceModel: "Pixel 7",
      appVersion: "3.5",
      syncCount: 4,
      createdAt: created,
      updatedAt: created,
      lastSyncAt: created,
    });
    await db.collection("users").doc(ALICE_UID).collection("proxies").doc("legacy_proxy").set({
      ...validProxyPayload(created),
      latencyMs: 55,
      exitIp: "1.2.3.4",
      country: "SG",
      createdAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserSummary(ALICE_UID, updated))
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("proxies").doc("legacy_proxy").set(validProxyPayload(updated))
  );

  // Cross-user access remains denied
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("proxies").get());
});

test("Inactive admin (active: false) is denied roles read, dashboard collections, and app_config/ads writes", async () => {
  const created = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("roles").doc(INACTIVE_ADMIN_UID).set({
      role: "admin",
      active: false,
    });
    await db.collection("users").doc(ALICE_UID).set(validUserSummary(ALICE_UID, created));
    await db.collection("app_config").doc("ads").set({ ads_enabled: true });
  });

  const inactiveAdminDb = testEnv.authenticatedContext(INACTIVE_ADMIN_UID).firestore();
  await assertFails(inactiveAdminDb.collection("roles").doc(INACTIVE_ADMIN_UID).get());
  await assertFails(inactiveAdminDb.collection("roles").get());
  await assertFails(inactiveAdminDb.collection("users").get());
  await assertFails(inactiveAdminDb.collection("sync_events").get());
  await assertFails(inactiveAdminDb.collection("app_config").doc("ads").set({ ads_enabled: false }));
  await assertFails(inactiveAdminDb.collection("app_config").doc("ads").update({ ads_enabled: false }));
});

test("Active admin (role: 'admin', active: true) can toggle app_config/ads and read roles/users, while sync_events and roles write remain denied", async () => {
  const created = new Date(Date.now() - 10000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ALICE_UID).set(validUserSummary(ALICE_UID, created));
    await db.collection("roles").doc(RBAC_ADMIN_UID).set({
      role: "admin",
      active: true,
    });
  });

  const adminDb = testEnv.authenticatedContext(RBAC_ADMIN_UID).firestore();
  await assertSucceeds(adminDb.collection("roles").doc(RBAC_ADMIN_UID).get());
  await assertSucceeds(adminDb.collection("roles").get());
  await assertSucceeds(adminDb.collection("users").get());
  await assertFails(adminDb.collection("sync_events").get());

  // Admin cannot modify /roles/{uid} from client (managed strictly on Firebase Console / Admin SDK)
  await assertFails(adminDb.collection("roles").doc(ALICE_UID).set({ role: "admin", active: true }));
  await assertFails(adminDb.collection("roles").doc(RBAC_ADMIN_UID).delete());

  // Admin can create/update /app_config/ads with valid schema
  const updated = new Date(Date.now() - 1000);
  await assertSucceeds(
    adminDb.collection("app_config").doc("ads").set({
      ads_enabled: false,
      updatedAt: updated,
      updatedBy: RBAC_ADMIN_UID,
    })
  );
  await assertSucceeds(
    adminDb.collection("app_config").doc("ads").update({
      ads_enabled: true,
      updatedAt: new Date(Date.now() - 500),
      updatedBy: RBAC_ADMIN_UID,
    })
  );

  // Admin cannot delete /app_config/ads, write invalid types, spoof updatedBy, or write other configId
  await assertFails(adminDb.collection("app_config").doc("ads").delete());
  await assertFails(adminDb.collection("app_config").doc("ads").set({ ads_enabled: "false" }));
  await assertFails(
    adminDb.collection("app_config").doc("ads").set({
      ads_enabled: false,
      updatedBy: ALICE_UID,
    })
  );
  await assertFails(
    adminDb.collection("app_config").doc("other_config").set({ ads_enabled: false })
  );

  // Deactivating admin role immediately revokes ads write and dashboard read
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("roles").doc(RBAC_ADMIN_UID).update({ active: false });
  });
  await assertFails(adminDb.collection("app_config").doc("ads").update({ ads_enabled: false }));
  await assertFails(adminDb.collection("roles").doc(RBAC_ADMIN_UID).get());
  await assertFails(adminDb.collection("users").get());
});
