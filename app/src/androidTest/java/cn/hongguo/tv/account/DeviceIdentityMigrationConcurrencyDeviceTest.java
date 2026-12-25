package cn.hongguo.tv.account;

import android.content.Context;
import android.os.Bundle;
import android.test.InstrumentationTestCase;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.sign.RequestSigner;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Revision-one upgrade regression for the committed-only identity boundary.
 *
 * The live method is intended to be run as the first process after replacing a
 * revision-one live QA installation with the new APK. It performs read-only
 * content requests concurrently so the migration validation and first UI
 * requests contend for the process-wide native signer.
 *
 * The isolated method below exercises the same migration state machine with a
 * latch-controlled validator. It never touches the application identity files
 * and is deterministic even if the live migration has already committed before
 * instrumentation attaches.
 */
public final class DeviceIdentityMigrationConcurrencyDeviceTest extends InstrumentationTestCase {
    private static final String STATE_FILE = "installation-identity-v1.json";

    public void testRevisionOneUpgradeConcurrentRequestsUseOnlyCommittedIdentity() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        String pkg = context.getPackageName();
        assertTrue("Only explicit live QA targets are allowed",
                "cn.hongguo.tv.qa.livearm32.qa".equals(pkg)
                        || "cn.hongguo.tv.qa.livearm64.qa".equals(pkg));
        Account beforeAccount = Account.load(context);
        assertFalse("No logged-in account may be used", beforeAccount.loggedIn());
        assertTrue("No session may be inherited",
                beforeAccount.cookie.isEmpty() && beforeAccount.token.isEmpty());

        DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(
                new File(context.getNoBackupFilesDir(), STATE_FILE));
        DeviceIdentityMigration.Snapshot initial;
        try (DeviceIdentityMigration.Lease ignored = storage.lock()) {
            initial = storage.load();
        }
        String initialStatus = DeviceIdentity.status();
        boolean initialPublished = DeviceIdentity.isMigrated();
        boolean migrationInProgressAtStart =
                !initialPublished && !"READY".equals(initialStatus);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<TaskOutcome>> tasks = new ArrayList<>();
        final Context app = context.getApplicationContext();
        for (final String label : new String[]{
                "catalog-identity", "ranking-identity", "account-sync-identity", "playback-identity"}) {
            tasks.add(guarded(label, () -> {
                ready.countDown();
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return TaskOutcome.identity(label, DeviceIdentity.awaitSnapshot(app));
            }));
        }
        tasks.add(guarded("catalog-browse", () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            Api.BrowsePage page = new Api(app).browse(0, "", "hot_score", 0, 6);
            return TaskOutcome.count("catalog-browse", page.items.size());
        }));
        tasks.add(guarded("ranking-read", () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            List<Api.Series> rows = new Api(app).rank("series", "recommend", 12);
            return TaskOutcome.count("ranking-read", rows.size());
        }));
        tasks.add(guarded("catalog-themes", () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            List<String[]> rows = new Api(app).themes(0);
            return TaskOutcome.count("catalog-themes", rows.size());
        }));
        tasks.add(guarded("catalog-fresh", () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            Api.BrowsePage page = new Api(app).browse(0, "", "online_time", 0, 6);
            return TaskOutcome.count("catalog-fresh", page.items.size());
        }));

        List<Future<TaskOutcome>> futures = new ArrayList<>();
        try {
            for (Callable<TaskOutcome> task : tasks) futures.add(pool.submit(task));
            assertTrue("All concurrent readers must reach the starting gate",
                    ready.await(10, TimeUnit.SECONDS));
            start.countDown();

            List<TaskOutcome> outcomes = new ArrayList<>();
            for (Future<TaskOutcome> future : futures) {
                outcomes.add(future.get(45, TimeUnit.SECONDS));
            }
            List<String> failures = new ArrayList<>();
            List<String> identityTuples = new ArrayList<>();
            int browseItems = -1;
            int rankItems = -1;
            int themeItems = -1;
            int freshItems = -1;
            for (TaskOutcome outcome : outcomes) {
                if (!outcome.ok) {
                    failures.add(outcome.label + "=" + outcome.failure);
                    continue;
                }
                if (outcome.identity != null) {
                    assertTrue("Concurrent readers must see committed identity",
                            outcome.identity.migrated());
                    identityTuples.add(Arrays.toString(outcome.identity.tuple()));
                } else if ("catalog-browse".equals(outcome.label)) {
                    browseItems = outcome.count;
                } else if ("ranking-read".equals(outcome.label)) {
                    rankItems = outcome.count;
                } else if ("catalog-themes".equals(outcome.label)) {
                    themeItems = outcome.count;
                } else if ("catalog-fresh".equals(outcome.label)) {
                    freshItems = outcome.count;
                }
            }
            assertTrue("Concurrent read-only requests failed: " + failures, failures.isEmpty());
            assertEquals("All identity readers must bind one committed tuple", 1,
                    new java.util.HashSet<>(identityTuples).size());
            assertTrue("Browse must return content", browseItems > 0);
            assertTrue("Ranking must return content", rankItems > 0);
            assertTrue("Theme selector must include the all-themes entry", themeItems > 0);
            assertTrue("Fresh browse must return content", freshItems > 0);

            DeviceIdentity.Snapshot committed = DeviceIdentity.awaitSnapshot(app);
            assertTrue(committed.migrated());
            DeviceIdentityMigration.Snapshot stored;
            try (DeviceIdentityMigration.Lease ignored = storage.lock()) {
                stored = storage.load();
            }
            assertNotNull("Durable identity state must exist", stored);
            assertEquals(DeviceIdentityMigration.Phase.COMMITTED, stored.phase());
            assertEquals(DeviceIdentityMigration.REGISTRY_REVISION, stored.registryRevision());
            assertEquals("This test requires the revision-one upgrade fixture",
                    1, stored.migratedFromRevision());
            assertEquals("One upgrade must consume one registration attempt",
                    1, stored.registrationAttempts());
            assertNotNull("Committed identity must retain its durable receipt", stored.receipt());
            assertNull("Committed identity must not retain a pending candidate", stored.candidate());
            assertTrue(committed.tuple()[0].equals(stored.active().deviceId())
                    && committed.tuple()[1].equals(stored.active().installId())
                    && committed.tuple()[2].equals(stored.active().cdid()));

            assertTrue("Native signer must be ready after concurrent reads",
                    RequestSigner.isReady());
            assertEquals("READY", RequestSigner.initializationStage());
            assertTrue("Candidate validation must be accepted or already durably reused",
                    "ACCEPTED".equals(Api.identityValidationStage())
                            || "NOT_STARTED".equals(Api.identityValidationStage()));
            String committedContext = signingContext(
                    committed.tuple()[0], committed.tuple()[1], committed.tuple()[2]);
            assertEquals("The process-wide native signer must stay on the committed context",
                    committedContext, initializedSignerContext());

            Account afterAccount = Account.load(context);
            assertEquals("Read-only regression must not modify the account",
                    beforeAccount.sessionIdentity(), afterAccount.sessionIdentity());

            Bundle evidence = new Bundle();
            evidence.putString("identityCheck", "revision-one-concurrent-upgrade");
            evidence.putBoolean("migrationInProgressAtStart", migrationInProgressAtStart);
            evidence.putString("initialStatus", initialStatus);
            evidence.putString("initialPhase",
                    initial == null || initial.phase() == null ? "ABSENT" : initial.phase().name());
            evidence.putInt("concurrentReads", outcomes.size());
            evidence.putInt("registrationAttempts", stored.registrationAttempts());
            evidence.putInt("migratedFromRevision", stored.migratedFromRevision());
            evidence.putInt("browseItems", browseItems);
            evidence.putInt("rankItems", rankItems);
            evidence.putInt("themeRows", themeItems);
            evidence.putInt("freshItems", freshItems);
            evidence.putString("signerStage", RequestSigner.initializationStage());
            evidence.putString("validationStage", Api.identityValidationStage());
            evidence.putBoolean("signerReady", RequestSigner.isReady());
            evidence.putBoolean("signerContextMatchesCommitted", true);
            getInstrumentation().sendStatus(2, evidence);
        } finally {
            start.countDown();
            for (Future<TaskOutcome> future : futures) future.cancel(true);
            pool.shutdownNow();
        }
    }

    public void testRevisionOneMigrationNeverPublishesLegacyOrSwitchesSignerContext()
            throws Exception {
        Context context = getInstrumentation().getTargetContext();
        File path = new File(context.getCacheDir(), "identity-race-" + System.nanoTime() + ".json");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch releaseValidator = new CountDownLatch(1);
        try {
            DeviceIdentityMigration.Seed oldSeed = new DeviceIdentityMigration.Seed(
                    "installation-old", "cdid-old", "request-old");
            DeviceIdentityMigration.Identity legacy = new DeviceIdentityMigration(
                    new DeviceIdentityMigration.FileStorage(path),
                    seed -> new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"),
                    candidate -> true,
                    () -> oldSeed).ensureIdentity(null);
            makeRevisionOne(path);
            DeviceIdentityMigration.Snapshot revisionOne;
            DeviceIdentityMigration.FileStorage storage =
                    new DeviceIdentityMigration.FileStorage(path);
            try (DeviceIdentityMigration.Lease ignored = storage.lock()) {
                revisionOne = storage.load();
            }
            assertEquals(1, revisionOne.registryRevision());
            assertEquals(0, revisionOne.migratedFromRevision());

            AtomicInteger registrations = new AtomicInteger();
            AtomicInteger validations = new AtomicInteger();
            AtomicReference<DeviceIdentityMigration.Identity> validated =
                    new AtomicReference<>();
            AtomicReference<DeviceIdentityMigration.Identity> published =
                    new AtomicReference<>();
            CountDownLatch validatorEntered = new CountDownLatch(1);
            CountDownLatch committed = new CountDownLatch(1);
            DeviceIdentityMigration.Seed nextSeed = new DeviceIdentityMigration.Seed(
                    "installation-next", "cdid-next", "request-next");
            DeviceIdentityMigration migration = new DeviceIdentityMigration(storage,
                    seed -> {
                        registrations.incrementAndGet();
                        assertSeed(nextSeed, seed);
                        return new DeviceIdentityMigration.RegistrationResult("55555555", "66666666");
                    },
                    candidate -> {
                        validations.incrementAndGet();
                        validated.set(candidate);
                        validatorEntered.countDown();
                        if (!releaseValidator.await(10, TimeUnit.SECONDS)) return false;
                        return true;
                    },
                    () -> nextSeed);

            Future<DeviceIdentityMigration.Identity> migrationFuture = pool.submit(() -> {
                DeviceIdentityMigration.Identity committedIdentity =
                        migration.ensureIdentity(null);
                published.set(committedIdentity);
                committed.countDown();
                return committedIdentity;
            });
            assertTrue("Migration must reach candidate validation",
                    validatorEntered.await(10, TimeUnit.SECONDS));
            assertNull("Runtime must not publish anything before commit", published.get());

            // The migration worker owns the storage lease while validation is paused.
            // Inspect its durable candidate on disk through a read-only JSON copy.
            DeviceIdentityMigration.Snapshot registered = readSnapshotUnlocked(path);
            assertEquals(DeviceIdentityMigration.Phase.REGISTERED, registered.phase());
            assertEquals(1, registered.migratedFromRevision());
            assertEquals("Legacy identity may remain only in migration storage",
                    legacy.deviceId(), registered.active().deviceId());
            assertEquals("The registered candidate must not replace active before validation",
                    validated.get().deviceId(), registered.candidate().deviceId());
            assertNull(registered.receipt());

            String[] legacyTuple = {
                    legacy.deviceId(), legacy.installId(), legacy.cdid(), "normal-old", "cold-old"
            };
            try {
                DeviceIdentity.committedOrThrow(legacyTuple, false, "LEGACY_VALIDATE");
                fail("The committed-only runtime boundary leaked the legacy identity");
            } catch (DeviceIdentity.IdentityNotReadyException expected) {
                assertEquals("设备身份初始化中，请重试", expected.getMessage());
            }

            CountDownLatch readersReady = new CountDownLatch(6);
            List<Future<DeviceIdentity.Snapshot>> readers = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                readers.add(pool.submit(() -> {
                    readersReady.countDown();
                    assertTrue(committed.await(10, TimeUnit.SECONDS));
                    DeviceIdentityMigration.Identity value = published.get();
                    assertNotNull("Committed publication must exist", value);
                    String[] tuple = {
                            value.deviceId(), value.installId(), value.cdid(),
                            "normal-committed", "cold-committed"
                    };
                    return DeviceIdentity.committedOrThrow(tuple, true, "READY");
                }));
            }
            assertTrue("Waiters must be blocked before commit",
                    readersReady.await(10, TimeUnit.SECONDS));
            for (Future<DeviceIdentity.Snapshot> reader : readers) {
                assertFalse("No reader may finish before validation commits", reader.isDone());
            }

            releaseValidator.countDown();
            DeviceIdentityMigration.Identity committedIdentity =
                    migrationFuture.get(15, TimeUnit.SECONDS);
            assertEquals(1, registrations.get());
            assertEquals(1, validations.get());
            assertNotNull(validated.get());
            assertEquals("55555555", committedIdentity.deviceId());
            for (Future<DeviceIdentity.Snapshot> reader : readers) {
                DeviceIdentity.Snapshot snapshot = reader.get(10, TimeUnit.SECONDS);
                assertTrue(snapshot.migrated());
                assertEquals(committedIdentity.deviceId(), snapshot.tuple()[0]);
            }

            DeviceIdentityMigration.Snapshot finalState;
            try (DeviceIdentityMigration.Lease ignored = storage.lock()) {
                finalState = storage.load();
            }
            assertEquals(DeviceIdentityMigration.Phase.COMMITTED, finalState.phase());
            assertEquals(1, finalState.migratedFromRevision());
            assertEquals(1, finalState.registrationAttempts());
            assertNotNull(finalState.receipt());
            assertNull(finalState.candidate());

            String[] candidateTuple = {
                    validated.get().deviceId(), validated.get().installId(), validated.get().cdid()
            };
            String[] committedTuple = {
                    committedIdentity.deviceId(), committedIdentity.installId(),
                    committedIdentity.cdid()
            };
            String candidateContext = (String) signingContext(
                    candidateTuple[0], candidateTuple[1], candidateTuple[2]);
            String committedContext = (String) signingContext(
                    committedTuple[0], committedTuple[1], committedTuple[2]);
            String legacyContext = (String) signingContext(
                    legacy.deviceId(), legacy.installId(), legacy.cdid());
            assertEquals("Validation and committed runtime must share one signer context",
                    candidateContext, committedContext);
            assertFalse("Legacy and committed identities must never share one signer context",
                    legacyContext.equals(committedContext));
        } finally {
            releaseValidator.countDown();
            pool.shutdownNow();
            deleteIdentityFiles(path);
        }
    }

    private static String signingContext(String deviceId, String installId, String cdid)
            throws Exception {
        Method method = RequestSigner.class.getDeclaredMethod(
                "contextKey", String.class, String[].class, String.class, int.class);
        method.setAccessible(true);
        return (String) method.invoke(null, "8662",
                new String[]{deviceId, installId, cdid}, "7.4.7.32", 74732);
    }

    private static DeviceIdentityMigration.Snapshot readSnapshotUnlocked(File path) throws Exception {
        JSONObject envelope = new JSONObject(
                new String(readAll(path), StandardCharsets.UTF_8));
        JSONObject payload = new JSONObject(envelope.getString("payload"));
        java.lang.reflect.Constructor<DeviceIdentityMigration.Snapshot> constructor =
                DeviceIdentityMigration.Snapshot.class.getDeclaredConstructor(
                        int.class, int.class, long.class, int.class,
                        DeviceIdentityMigration.Phase.class, DeviceIdentityMigration.Origin.class,
                        DeviceIdentityMigration.Identity.class, DeviceIdentityMigration.Seed.class,
                        DeviceIdentityMigration.Identity.class, DeviceIdentityMigration.Receipt.class,
                        String.class, String.class);
        constructor.setAccessible(true);
        JSONObject active = payload.optJSONObject("active");
        JSONObject candidate = payload.optJSONObject("candidate");
        DeviceIdentityMigration.Identity legacy = active == null ? null
                : new DeviceIdentityMigration.Identity(active.getString("deviceId"),
                active.getString("installId"), active.getString("cdid"));
        DeviceIdentityMigration.Seed seed = new DeviceIdentityMigration.Seed(
                payload.getJSONObject("seed").getString("installationId"),
                payload.getJSONObject("seed").getString("cdid"),
                payload.getJSONObject("seed").getString("requestId"));
        DeviceIdentityMigration.Identity pending = candidate == null ? null
                : new DeviceIdentityMigration.Identity(candidate.getString("deviceId"),
                candidate.getString("installId"), candidate.getString("cdid"));
        return constructor.newInstance(
                payload.getInt("registryRevision"), payload.optInt("migratedFromRevision", 0),
                payload.getLong("generation"), payload.getInt("registrationAttempts"),
                DeviceIdentityMigration.Phase.valueOf(payload.getString("phase")),
                DeviceIdentityMigration.Origin.valueOf(payload.getString("origin")),
                legacy, seed, pending, null,
                payload.optString("normalSessionId", ""), payload.optString("coldSessionId", ""));
    }

    private static String initializedSignerContext() throws Exception {
        Field field = RequestSigner.class.getDeclaredField("initializedContext");
        field.setAccessible(true);
        Object value = field.get(null);
        return value == null ? "" : (String) value;
    }

    private static void assertSeed(DeviceIdentityMigration.Seed expected,
                                   DeviceIdentityMigration.Seed actual) {
        assertEquals(expected.installationId(), actual.installationId());
        assertEquals(expected.cdid(), actual.cdid());
        assertEquals(expected.requestId(), actual.requestId());
    }

    private static void makeRevisionOne(File path) throws Exception {
        for (File copy : new File[]{path, new File(path + ".bak")}) {
            if (!copy.isFile()) continue;
            rewrite(copy, payload -> {
                payload.put("registryRevision", 1);
                payload.getJSONObject("receipt").put("registryRevision", 1);
                payload.remove("migratedFromRevision");
                payload.remove("normalSessionId");
                payload.remove("coldSessionId");
            });
        }
        new File(path + ".new").delete();
        new File(path + ".bak.new").delete();
    }

    private static void rewrite(File file, Rewrite change) throws Exception {
        JSONObject envelope = new JSONObject(
                new String(readAll(file), StandardCharsets.UTF_8));
        JSONObject payload = new JSONObject(envelope.getString("payload"));
        change.apply(payload);
        String serialized = payload.toString();
        StringBuilder digest = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256")
                .digest(serialized.getBytes(StandardCharsets.UTF_8))) {
            digest.append(String.format(Locale.ROOT, "%02x", value & 255));
        }
        envelope.put("payload", serialized).put("sha256", digest.toString());
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(envelope.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private static void deleteIdentityFiles(File path) {
        for (String suffix : new String[]{"", ".bak", ".new", ".bak.new", ".lck"}) {
            new File(path.getPath() + suffix).delete();
        }
    }

    private interface Rewrite {
        void apply(JSONObject payload) throws Exception;
    }

    private interface TaskBody {
        TaskOutcome run() throws Exception;
    }

    private static Callable<TaskOutcome> guarded(String label, TaskBody body) {
        return () -> {
            try {
                return body.run();
            } catch (Exception error) {
                return TaskOutcome.failed(label, error);
            }
        };
    }

    private static final class TaskOutcome {
        final String label;
        final boolean ok;
        final String failure;
        final DeviceIdentity.Snapshot identity;
        final int count;

        private TaskOutcome(String label, boolean ok, String failure,
                            DeviceIdentity.Snapshot identity, int count) {
            this.label = label;
            this.ok = ok;
            this.failure = failure;
            this.identity = identity;
            this.count = count;
        }

        static TaskOutcome identity(String label, DeviceIdentity.Snapshot snapshot) {
            return new TaskOutcome(label, true, "", snapshot, -1);
        }

        static TaskOutcome count(String label, int count) {
            return new TaskOutcome(label, true, "", null, count);
        }

        static TaskOutcome failed(String label, Throwable error) {
            String detail;
            if (error instanceof RequestSigner.SigningException) {
                detail = "SIGNING_" + ((RequestSigner.SigningException) error).getCode();
            } else if (error instanceof DeviceIdentity.IdentityNotReadyException) {
                detail = "IDENTITY_" + ((DeviceIdentity.IdentityNotReadyException) error).reason();
            } else {
                detail = error.getClass().getSimpleName();
            }
            return new TaskOutcome(label, false, detail, null, -1);
        }
    }
}
