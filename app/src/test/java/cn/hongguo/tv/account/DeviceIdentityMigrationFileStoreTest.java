package cn.hongguo.tv.account;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class DeviceIdentityMigrationFileStoreTest {
    @Rule public TemporaryFolder files = new TemporaryFolder(fixtureDirectory());

    @Test public void committedIdentitySurvivesPrimaryCorruptionWithoutRegisteringAgain() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration migration = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path), seed ->
                new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"), candidate -> true,
                () -> new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture"));
        DeviceIdentityMigration.Identity first = migration.ensureIdentity(null);
        try (FileOutputStream output = new FileOutputStream(path)) {
            output.write("corrupt fixture".getBytes("UTF-8"));
        }

        DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path), null, null,
                () -> { throw new AssertionError("A committed backup must not create a new seed"); })
                .ensureIdentity(null);

        assertEquals(first.deviceId(), restored.deviceId());
        assertEquals(first.installId(), restored.installId());
        assertEquals(first.cdid(), restored.cdid());
    }

    @Test public void failedValidationCandidateSurvivesRestartAndPrimaryCorruption() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration migration = migration(path, candidate -> false);
        assertFailure("VALIDATION_PENDING", migration);
        overwrite(path, "truncated fixture".getBytes(StandardCharsets.UTF_8));
        DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path), null, candidate -> true,
                () -> { throw new AssertionError("A saved candidate must retain its seed"); }).ensureIdentity(null);
        assertEquals("33333333", restored.deviceId());
        assertEquals("44444444", restored.installId());
        assertEquals("cdid-fixture", restored.cdid());
    }

    @Test public void corruptAllCopiesFailsClosedInsteadOfGeneratingAnotherInstallation() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        migration(path, candidate -> true).ensureIdentity(null);
        overwrite(path, "broken".getBytes(StandardCharsets.UTF_8));
        overwrite(new File(path + ".bak"), "broken".getBytes(StandardCharsets.UTF_8));
        assertFailure("STORAGE_CORRUPT", new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                seed -> { throw new AssertionError("Corruption must not register again"); },
                candidate -> { throw new AssertionError("Corruption must not validate again"); },
                () -> { throw new AssertionError("Corruption must not rotate the installation"); }));
    }

    @Test public void futureSchemaCannotSilentlyDowngradeToTheBackup() throws Exception {
        for (String field : new String[]{"schema", "registryRevision"}) {
            File path = new File(files.newFolder(), "identity.json");
            migration(path, candidate -> true).ensureIdentity(null);
            rewrite(path, payload -> payload.put(field, field.equals("schema") ? 2 : 99));
            assertFailure(field.equals("schema") ? "UNSUPPORTED_SCHEMA" : "UNSUPPORTED_REGISTRY_REVISION",
                    new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path), null, null));
        }
    }

    @Test public void sameGenerationConflictCannotSelectAnArbitraryIdentity() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        migration(path, candidate -> true).ensureIdentity(null);
        rewrite(new File(path + ".bak"), payload -> payload.getJSONObject("active").put("deviceId", "55555555"));
        assertFailure("STORAGE_CONFLICT", new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path), null, null));
    }

    @Test public void newestCompleteStagingWinsOverConflictingOlderCopies() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration.FileStorage storage = new DeviceIdentityMigration.FileStorage(path);
        assertFailure("REGISTRAR_UNAVAILABLE", new DeviceIdentityMigration(storage, null, null,
                () -> new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture")));
        byte[] pending = Files.readAllBytes(path.toPath());
        assertFailure("VALIDATION_PENDING", migration(path, candidate -> false));
        byte[] registered = Files.readAllBytes(path.toPath());
        overwrite(new File(path + ".new"), registered);
        overwrite(path, pending);
        overwrite(new File(path + ".bak"), pending);
        rewrite(new File(path + ".bak"), payload -> payload.getJSONObject("seed").put("requestId", "older-fixture"));

        DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(storage, null, candidate -> true,
                () -> { throw new AssertionError("Recovery must not rotate the saved candidate"); }).ensureIdentity(null);

        assertEquals("33333333", restored.deviceId());
        assertFalse(new File(path + ".new").exists());
        assertFalse(new File(path + ".bak.new").exists());
    }

    @Test public void incompleteStagingCannotOverrideTheCommittedReceipt() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration.Identity committed = migration(path, candidate -> true).ensureIdentity(null);
        overwrite(new File(path + ".new"), "{partial fixture".getBytes(StandardCharsets.UTF_8));
        DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path), null, null).ensureIdentity(null);
        assertEquals(committed.deviceId(), restored.deviceId());
        assertEquals(committed.installId(), restored.installId());
        assertFalse(new File(path + ".new").exists());
    }

    @Test public void retryLimitSurvivesRestartsAndPrimaryCorruption() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        AtomicInteger registrations = new AtomicInteger();
        AtomicInteger seeds = new AtomicInteger();
        for (int attempt = 0; attempt < 5; attempt++) {
            DeviceIdentityMigration migration = new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                    seed -> {
                        registrations.incrementAndGet();
                        throw new java.io.IOException("fixture-private-registration");
                    }, candidate -> { throw new AssertionError("Unregistered identity cannot validate"); }, () -> {
                        seeds.incrementAndGet();
                        return new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture");
                    });
            assertFailure(attempt < 3 ? "REGISTER" : "REGISTER_RETRY_EXHAUSTED", migration);
            overwrite(path, "partial fixture".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(3, registrations.get());
        assertEquals(1, seeds.get());
    }

    @Test public void oldSnapshotWithoutAttemptCountStillResumesTheCandidateAndReceipt() throws Exception {
        for (boolean committed : new boolean[]{false, true}) {
            File path = new File(files.newFolder(), "identity.json");
            if (committed) migration(path, candidate -> true).ensureIdentity(null);
            else assertFailure("VALIDATION_PENDING", migration(path, candidate -> false));
            for (File copy : new File[]{path, new File(path + ".bak")})
                rewrite(copy, payload -> payload.remove("registrationAttempts"));
            AtomicInteger validations = new AtomicInteger();
            DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                    seed -> { throw new AssertionError("Older saved candidate cannot register again"); },
                    candidate -> { validations.incrementAndGet(); return true; },
                    () -> { throw new AssertionError("Older snapshot must retain its seed"); }).ensureIdentity(null);
            assertEquals("33333333", restored.deviceId());
            assertEquals(committed ? 0 : 1, validations.get());
        }
    }

    @Test public void newestBackupStagingCanRestoreTheOnlyCommittedReceipt() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        migration(path, candidate -> true).ensureIdentity(null);
        byte[] committed = Files.readAllBytes(path.toPath());
        overwrite(new File(path + ".bak.new"), committed);
        for (File broken : new File[]{path, new File(path + ".bak"), new File(path + ".new")})
            overwrite(broken, "partial fixture".getBytes(StandardCharsets.UTF_8));
        DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                seed -> { throw new AssertionError("Committed staging cannot register again"); },
                candidate -> { throw new AssertionError("Committed staging cannot validate again"); },
                () -> { throw new AssertionError("Committed staging cannot rotate its seed"); }).ensureIdentity(null);
        assertEquals("33333333", restored.deviceId());
        assertArrayEquals(committed, Files.readAllBytes(path.toPath()));
        assertArrayEquals(committed, Files.readAllBytes(new File(path + ".bak").toPath()));
        assertFalse(new File(path + ".new").exists());
        assertFalse(new File(path + ".bak.new").exists());
    }

    @Test public void completedBackupWriteSurvivesFailureReplacingPrimary() throws Exception {
        for (boolean failDuringCommit : new boolean[]{false, true}) {
            File path = new File(files.newFolder(), "identity.json");
            File obstructedStaging = new File(path + ".new");
            AtomicInteger registrations = new AtomicInteger();
            AtomicInteger validations = new AtomicInteger();
            DeviceIdentityMigration migration = new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                    seed -> {
                        registrations.incrementAndGet();
                        if (!failDuringCommit) assertTrue(obstructedStaging.mkdir());
                        return new DeviceIdentityMigration.RegistrationResult("33333333", "44444444");
                    }, candidate -> {
                        validations.incrementAndGet();
                        if (failDuringCommit) assertTrue(obstructedStaging.mkdir());
                        return true;
                    }, () -> new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture"));
            assertFailure("STORAGE", migration);
            Files.delete(obstructedStaging.toPath());
            DeviceIdentityMigration.Identity restored = new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                    seed -> { throw new AssertionError("Completed backup cannot register again"); },
                    candidate -> { validations.incrementAndGet(); return true; },
                    () -> { throw new AssertionError("Completed backup must retain its seed"); }).ensureIdentity(null);
            assertEquals("33333333", restored.deviceId());
            assertEquals(1, registrations.get());
            assertEquals(1, validations.get());
        }
    }

    @Test public void revisionOneCommittedIdentityRotatesOnlyAfterValidation() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration.Seed oldSeed = new DeviceIdentityMigration.Seed(
                "installation-old", "cdid-old", "request-old");
        DeviceIdentityMigration.Identity original = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"),
                candidate -> true, () -> oldSeed).ensureIdentity(null);
        makeRevisionOne(path);
        AtomicInteger registrations = new AtomicInteger();
        AtomicInteger validations = new AtomicInteger();
        AtomicInteger seeds = new AtomicInteger();
        DeviceIdentityMigration.Seed rotated = new DeviceIdentityMigration.Seed(
                "installation-v2", "cdid-v2", "request-v2");
        DeviceIdentityMigration migration = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> {
                    assertSeed(rotated, seed);
                    registrations.incrementAndGet();
                    return new DeviceIdentityMigration.RegistrationResult("55555555", "66666666");
                },
                candidate -> { validations.incrementAndGet(); return false; },
                () -> { seeds.incrementAndGet(); return rotated; });
        assertFailure("VALIDATION_PENDING", migration);
        DeviceIdentityMigration.Snapshot pending;
        try (DeviceIdentityMigration.Lease ignored =
                     new DeviceIdentityMigration.FileStorage(path).lock()) {
            pending = new DeviceIdentityMigration.FileStorage(path).load();
        }
        assertEquals(DeviceIdentityMigration.REGISTRY_REVISION, pending.registryRevision());
        assertEquals(1, pending.migratedFromRevision());
        assertEquals(DeviceIdentityMigration.Phase.REGISTERED, pending.phase());
        assertEquals(original.deviceId(), pending.active().deviceId());
        assertEquals("55555555", pending.candidate().deviceId());
        assertNull(pending.receipt());
        assertEquals("installation-old#1", pending.normalSessionId());
        assertEquals("request-old", pending.coldSessionId());
        assertEquals(1, registrations.get());
        assertEquals(1, seeds.get());

        DeviceIdentityMigration.Identity committed = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> { throw new AssertionError("A saved candidate cannot register again"); },
                candidate -> {
                    assertEquals("55555555", candidate.deviceId());
                    assertEquals("66666666", candidate.installId());
                    assertEquals("cdid-v2", candidate.cdid());
                    validations.incrementAndGet();
                    return true;
                },
                () -> { throw new AssertionError("A saved rotation cannot choose another seed"); })
                .ensureIdentity(null);
        assertEquals("55555555", committed.deviceId());
        assertEquals("66666666", committed.installId());
        assertEquals("cdid-v2", committed.cdid());
        assertEquals(1, registrations.get());
        assertEquals(2, validations.get());

        DeviceIdentityMigration.Snapshot stored;
        try (DeviceIdentityMigration.Lease ignored =
                     new DeviceIdentityMigration.FileStorage(path).lock()) {
            stored = new DeviceIdentityMigration.FileStorage(path).load();
        }
        assertEquals(DeviceIdentityMigration.Phase.COMMITTED, stored.phase());
        assertEquals(DeviceIdentityMigration.REGISTRY_REVISION, stored.receipt().registryRevision());
        assertEquals(1, stored.migratedFromRevision());
        assertEquals("installation-old#1", stored.normalSessionId());
        assertEquals("request-old", stored.coldSessionId());
        assertEquals("55555555", noCallbacks(path).ensureIdentity(null).deviceId());
        assertEquals(1, registrations.get());
        assertEquals(2, validations.get());
    }

    @Test public void revisionOneRotationDoesNotRepeatAfterARegistrationFailure() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                seed -> new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"),
                candidate -> true,
                () -> new DeviceIdentityMigration.Seed("installation-old", "cdid-old", "request-old"))
                .ensureIdentity(null);
        makeRevisionOne(path);
        AtomicInteger seedCalls = new AtomicInteger();
        DeviceIdentityMigration.Seed rotated = new DeviceIdentityMigration.Seed(
                "installation-v2", "cdid-v2", "request-v2");
        DeviceIdentityMigration.Seed chosen = rotated;
        DeviceIdentityMigration first = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> {
                    assertSeed(rotated, seed);
                    throw new IOException("fixture-private-register");
                },
                candidate -> { throw new AssertionError("Unregistered candidate cannot validate"); },
                () -> { seedCalls.incrementAndGet(); return chosen; });
        assertFailure("REGISTER", first);
        DeviceIdentityMigration.Snapshot pending;
        try (DeviceIdentityMigration.Lease ignored =
                     new DeviceIdentityMigration.FileStorage(path).lock()) {
            pending = new DeviceIdentityMigration.FileStorage(path).load();
        }
        assertEquals(DeviceIdentityMigration.Phase.PENDING, pending.phase());
        assertEquals(DeviceIdentityMigration.REGISTRY_REVISION, pending.registryRevision());
        assertEquals(1, pending.registrationAttempts());
        assertEquals("33333333", pending.active().deviceId());
        assertEquals("installation-old#1", pending.normalSessionId());

        DeviceIdentityMigration.Identity committed = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> {
                    assertSeed(rotated, seed);
                    return new DeviceIdentityMigration.RegistrationResult("55555555", "66666666");
                },
                candidate -> true,
                () -> { throw new AssertionError("Failed registration must retry the same rotation seed"); })
                .ensureIdentity(null);
        assertEquals("55555555", committed.deviceId());
        assertEquals(1, seedCalls.get());
        assertEquals("55555555", noCallbacks(path).ensureIdentity(null).deviceId());
    }

    @Test public void revisionOneSeedFailureLeavesTheOldCommittedSnapshotUntouched() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                seed -> new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"),
                candidate -> true,
                () -> new DeviceIdentityMigration.Seed("installation-old", "cdid-old", "request-old"))
                .ensureIdentity(null);
        makeRevisionOne(path);
        byte[] before = Files.readAllBytes(path.toPath());
        assertFailure("SEED", new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> { throw new AssertionError("No seed was available"); },
                candidate -> { throw new AssertionError("No candidate was registered"); },
                () -> { throw new IOException("fixture-private-seed"); }));
        assertArrayEquals(before, Files.readAllBytes(path.toPath()));
        JSONObject stored = new JSONObject(new String(Files.readAllBytes(path.toPath()),
                StandardCharsets.UTF_8));
        assertEquals(1, new JSONObject(stored.getString("payload")).getInt("registryRevision"));
    }

    @Test public void revisionTwoIdentityMigratedFromOneRotatesToCurrentRevisionOnce() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        DeviceIdentityMigration.Identity original = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"),
                candidate -> true,
                () -> new DeviceIdentityMigration.Seed("installation-old", "cdid-old", "request-old"))
                .ensureIdentity(null);
        makeRevisionTwoFromOne(path);
        AtomicInteger registrations = new AtomicInteger();
        AtomicInteger validations = new AtomicInteger();
        DeviceIdentityMigration.Seed rotated = new DeviceIdentityMigration.Seed(
                "installation-v3", "cdid-v3", "request-v3");
        DeviceIdentityMigration migration = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> {
                    assertSeed(rotated, seed);
                    registrations.incrementAndGet();
                    return new DeviceIdentityMigration.RegistrationResult("55555555", "66666666");
                },
                candidate -> { validations.incrementAndGet(); return false; },
                () -> rotated);
        assertFailure("VALIDATION_PENDING", migration);

        DeviceIdentityMigration.Snapshot pending;
        try (DeviceIdentityMigration.Lease ignored =
                     new DeviceIdentityMigration.FileStorage(path).lock()) {
            pending = new DeviceIdentityMigration.FileStorage(path).load();
        }
        assertEquals(DeviceIdentityMigration.REGISTRY_REVISION, pending.registryRevision());
        assertEquals(2, pending.migratedFromRevision());
        assertEquals(DeviceIdentityMigration.Phase.REGISTERED, pending.phase());
        assertEquals(original.deviceId(), pending.active().deviceId());
        assertEquals("55555555", pending.candidate().deviceId());
        assertEquals("installation-old#1", pending.normalSessionId());
        assertEquals("request-old", pending.coldSessionId());

        DeviceIdentityMigration.Identity committed = new DeviceIdentityMigration(
                new DeviceIdentityMigration.FileStorage(path),
                seed -> { throw new AssertionError("Saved rev3 candidate cannot register again"); },
                candidate -> {
                    assertEquals("55555555", candidate.deviceId());
                    validations.incrementAndGet();
                    return true;
                },
                () -> { throw new AssertionError("Saved rev3 rotation cannot choose another seed"); })
                .ensureIdentity(null);
        assertEquals("55555555", committed.deviceId());
        assertEquals("66666666", committed.installId());
        assertEquals(1, registrations.get());
        assertEquals(2, validations.get());

        DeviceIdentityMigration.Snapshot stored;
        try (DeviceIdentityMigration.Lease ignored =
                     new DeviceIdentityMigration.FileStorage(path).lock()) {
            stored = new DeviceIdentityMigration.FileStorage(path).load();
        }
        assertEquals(DeviceIdentityMigration.Phase.COMMITTED, stored.phase());
        assertEquals(DeviceIdentityMigration.REGISTRY_REVISION, stored.receipt().registryRevision());
        assertEquals(2, stored.migratedFromRevision());
        assertEquals("installation-old#1", stored.normalSessionId());
        assertEquals("request-old", stored.coldSessionId());
    }

    @Test public void invalidAttemptCountersFailClosedWithoutCallbacks() throws Exception {
        for (Object invalid : new Object[]{-1, 4, 0, "1", 1.5, JSONObject.NULL, Long.MAX_VALUE}) {
            File path = new File(files.newFolder(), "identity.json");
            assertFailure("VALIDATION_PENDING", migration(path, candidate -> false));
            for (File copy : new File[]{path, new File(path + ".bak")})
                rewrite(copy, payload -> payload.put("registrationAttempts", invalid));
            assertFailure("STORAGE_CORRUPT", noCallbacks(path));
        }
    }

    @Test public void invalidReceiptCannotBecomeAnUnregisteredInstallation() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        migration(path, candidate -> true).ensureIdentity(null);
        for (File copy : new File[]{path, new File(path + ".bak")})
            rewrite(copy, payload -> payload.getJSONObject("receipt").put("generation", 999));
        assertFailure("STORAGE_CORRUPT", noCallbacks(path));
    }

    @Test public void exhaustedGenerationCannotInvokeRegistrationOrValidation() throws Exception {
        for (boolean registered : new boolean[]{false, true}) {
            for (long remaining = 0; remaining < (registered ? 1 : 3); remaining++) {
                File path = new File(files.newFolder(), "identity.json");
                if (registered) assertFailure("VALIDATION_PENDING", migration(path, candidate -> false));
                else assertFailure("REGISTRAR_UNAVAILABLE", new DeviceIdentityMigration(
                        new DeviceIdentityMigration.FileStorage(path), null, null,
                        () -> new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture")));
                long generation = Long.MAX_VALUE - remaining;
                for (File copy : new File[]{path, new File(path + ".bak")})
                    rewrite(copy, payload -> payload.put("generation", generation));
                assertFailure("STATE", noCallbacks(path));
            }
        }
    }

    @Test public void lastAvailableGenerationsCanStillCommitAndRestart() throws Exception {
        for (boolean registered : new boolean[]{false, true}) {
            File path = new File(files.newFolder(), "identity.json");
            if (registered) assertFailure("VALIDATION_PENDING", migration(path, candidate -> false));
            else assertFailure("REGISTRAR_UNAVAILABLE", new DeviceIdentityMigration(
                    new DeviceIdentityMigration.FileStorage(path), null, null,
                    () -> new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture")));
            long generation = Long.MAX_VALUE - (registered ? 1 : 3);
            for (File copy : new File[]{path, new File(path + ".bak")})
                rewrite(copy, payload -> payload.put("generation", generation));
            assertEquals("33333333", migration(path, candidate -> true).ensureIdentity(null).deviceId());
            assertEquals("33333333", noCallbacks(path).ensureIdentity(null).deviceId());
        }
    }

    @Test public void separateJvmProcessesShareOneRegistrationAndReceipt() throws Exception {
        File directory = files.newFolder();
        File path = new File(directory, "identity.json");
        File events = new File(directory, "events.txt");
        String javaCommand = new File(System.getProperty("java.home"), "bin/java.exe").getPath();
        if (!new File(javaCommand).isFile()) javaCommand = new File(System.getProperty("java.home"), "bin/java").getPath();
        List<Process> workers = new ArrayList<>();
        List<File> outputs = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                File output = new File(directory, "worker-" + i + ".log");
                outputs.add(output);
                workers.add(new ProcessBuilder(javaCommand, "-cp", offlineWorkerClasspath(),
                        OfflineWorker.class.getName(), path.getPath(), events.getPath())
                        .redirectErrorStream(true).redirectOutput(output).start());
            }
            for (int i = 0; i < workers.size(); i++) {
                Process worker = workers.get(i);
                assertTrue("Offline worker timed out", worker.waitFor(10, TimeUnit.SECONDS));
                assertEquals(new String(Files.readAllBytes(outputs.get(i).toPath()), StandardCharsets.UTF_8), 0, worker.exitValue());
            }
            List<String> recorded = Files.readAllLines(events.toPath(), StandardCharsets.UTF_8);
            assertEquals(1, java.util.Collections.frequency(recorded, "SEED"));
            assertEquals(1, java.util.Collections.frequency(recorded, "REGISTER"));
            assertEquals(1, java.util.Collections.frequency(recorded, "VALIDATE"));
            assertEquals("33333333", noCallbacks(path).ensureIdentity(null).deviceId());
        } finally {
            for (Process worker : workers) if (worker.isAlive()) worker.destroyForcibly();
        }
    }

    public static final class OfflineWorker {
        public static void main(String[] args) throws Exception {
            File path = new File(args[0]);
            File events = new File(args[1]);
            new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path), seed -> {
                event(events, "REGISTER");
                return new DeviceIdentityMigration.RegistrationResult("33333333", "44444444");
            }, candidate -> { event(events, "VALIDATE"); return true; }, () -> {
                event(events, "SEED");
                return new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture");
            }).ensureIdentity(null);
        }

        private static void event(File file, String value) throws Exception {
            Files.write(file.toPath(), java.util.Collections.singletonList(value), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }
    }

    private static String offlineWorkerClasspath() throws Exception {
        java.util.Set<String> entries = new java.util.LinkedHashSet<>();
        for (Class<?> dependency : new Class<?>[]{OfflineWorker.class, DeviceIdentityMigration.class,
                JSONObject.class, Test.class, org.hamcrest.Matcher.class})
            entries.add(new File(dependency.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath());
        return String.join(File.pathSeparator, entries);
    }

    @Test public void separateFileStoreInstancesSerializeConcurrentRegistrations() throws Exception {
        File path = new File(files.newFolder(), "identity.json");
        AtomicInteger registrations = new AtomicInteger();
        AtomicInteger validations = new AtomicInteger();
        AtomicInteger seeds = new AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<DeviceIdentityMigration.Identity>> pending = new ArrayList<>();
            for (int i = 0; i < 12; i++) pending.add(workers.submit(() -> {
                DeviceIdentityMigration migration = new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                        seed -> { registrations.incrementAndGet(); return new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"); },
                        candidate -> { validations.incrementAndGet(); return true; },
                        () -> { seeds.incrementAndGet(); return new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture"); });
                start.await();
                return migration.ensureIdentity(null);
            }));
            start.countDown();
            for (Future<DeviceIdentityMigration.Identity> result : pending)
                assertEquals("33333333", result.get(10, TimeUnit.SECONDS).deviceId());
            assertEquals(1, registrations.get());
            assertEquals(1, validations.get());
            assertEquals(1, seeds.get());
        } finally { workers.shutdownNow(); }
    }

    private static DeviceIdentityMigration migration(File path, DeviceIdentityMigration.Validator validator) {
        return new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path), seed ->
                new DeviceIdentityMigration.RegistrationResult("33333333", "44444444"), validator,
                () -> new DeviceIdentityMigration.Seed("installation-fixture", "cdid-fixture", "request-fixture"));
    }

    private static DeviceIdentityMigration noCallbacks(File path) {
        return new DeviceIdentityMigration(new DeviceIdentityMigration.FileStorage(path),
                seed -> { throw new AssertionError("Invalid or committed state cannot register"); },
                candidate -> { throw new AssertionError("Invalid or committed state cannot validate"); },
                () -> { throw new AssertionError("Invalid or committed state cannot rotate its seed"); });
    }

    private static void assertSeed(DeviceIdentityMigration.Seed expected, DeviceIdentityMigration.Seed actual) {
        assertEquals(expected.installationId(), actual.installationId());
        assertEquals(expected.cdid(), actual.cdid());
        assertEquals(expected.requestId(), actual.requestId());
    }

    /** Downgrade only the fixture metadata to the exact revision-one on-disk shape. */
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
    }

    /** Simulate the shipped revision-two snapshot that had itself rotated from revision one. */
    private static void makeRevisionTwoFromOne(File path) throws Exception {
        for (File copy : new File[]{path, new File(path + ".bak")}) {
            if (!copy.isFile()) continue;
            rewrite(copy, payload -> {
                payload.put("registryRevision", 2);
                payload.getJSONObject("receipt").put("registryRevision", 2);
                payload.put("migratedFromRevision", 1);
            });
        }
    }

    private static void assertFailure(String code, DeviceIdentityMigration migration) throws Exception {
        try {
            migration.ensureIdentity(null);
            fail("Migration must fail closed");
        } catch (DeviceIdentityMigration.MigrationException failure) {
            assertEquals(code, failure.code());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        }
    }

    private interface Rewrite { void apply(JSONObject payload) throws Exception; }

    private static void rewrite(File file, Rewrite change) throws Exception {
        JSONObject envelope = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        JSONObject payload = new JSONObject(envelope.getString("payload"));
        change.apply(payload);
        String serialized = payload.toString();
        StringBuilder digest = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(serialized.getBytes(StandardCharsets.UTF_8)))
            digest.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        envelope.put("payload", serialized).put("sha256", digest.toString());
        overwrite(file, envelope.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void overwrite(File file, byte[] content) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) { output.write(content); }
    }

    private static File fixtureDirectory() {
        File directory = new File("build/tmp/device-identity-tests").getAbsoluteFile();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Fixture directory unavailable");
        return directory;
    }
}
