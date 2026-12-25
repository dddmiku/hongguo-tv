package cn.hongguo.tv.account;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One installation, one durable registration seed. No account, network or
 * Android dependency belongs here; adapters supply persistence and validation.
 */
public final class DeviceIdentityMigration {
    public static final int SCHEMA = 1;
    public static final int REGISTRY_REVISION = 3;
    private static final int[] MIGRATABLE_REVISIONS = {1, 2};
    private static final int MAX_REGISTRATION_ATTEMPTS = 3;

    public enum Phase { PENDING, REGISTERED, COMMITTED }
    public enum Origin { FRESH, LEGACY }

    /** Implementations serialize all load/save operations in the returned lease. */
    public interface Storage {
        Lease lock() throws IOException;
        Snapshot load() throws IOException;
        void save(Snapshot snapshot) throws IOException;
    }

    public interface Lease extends AutoCloseable {
        @Override void close() throws IOException;
    }

    public interface Registrar {
        RegistrationResult register(Seed seed) throws Exception;
    }

    public interface Validator {
        boolean validate(Identity candidate) throws Exception;
    }

    public interface SeedFactory {
        Seed create() throws Exception;
    }

    /** Fixed diagnostic codes only. Adapter exception text is never retained. */
    public static final class MigrationException extends IOException {
        private final String code;
        private MigrationException(String code) {
            super("Identity migration " + code);
            this.code = code;
        }
        public String code() { return code; }
    }

    public static final class Identity {
        private final String deviceId;
        private final String installId;
        private final String cdid;
        private final String klinkEgdi;

        public Identity(String deviceId, String installId, String cdid) {
            this(deviceId, installId, cdid, "");
        }

        public Identity(String deviceId, String installId, String cdid, String klinkEgdi) {
            if (!registeredId(deviceId) || !registeredId(installId) || !opaqueId(cdid))
                throw new IllegalArgumentException("Invalid identity");
            if (klinkEgdi == null || (!klinkEgdi.isEmpty() && !opaqueId(klinkEgdi)))
                throw new IllegalArgumentException("Invalid identity");
            this.deviceId = deviceId;
            this.installId = installId;
            this.cdid = cdid;
            this.klinkEgdi = klinkEgdi;
        }

        public String deviceId() { return deviceId; }
        public String installId() { return installId; }
        public String cdid() { return cdid; }
        public String klinkEgdi() { return klinkEgdi; }
        @Override public String toString() { return "Identity[private]"; }
    }

    public static final class Seed {
        private final String installationId;
        private final String cdid;
        private final String requestId;

        public Seed(String installationId, String cdid, String requestId) {
            if (!opaqueId(installationId) || !opaqueId(cdid) || !opaqueId(requestId))
                throw new IllegalArgumentException("Invalid registration seed");
            this.installationId = installationId;
            this.cdid = cdid;
            this.requestId = requestId;
        }

        public String installationId() { return installationId; }
        public String cdid() { return cdid; }
        public String requestId() { return requestId; }
        @Override public String toString() { return "RegistrationSeed[private]"; }
    }

    /** Untrusted registrar result, checked before it can become a candidate. */
    public static final class RegistrationResult {
        private final String deviceId;
        private final String installId;
        private final String klinkEgdi;

        public RegistrationResult(String deviceId, String installId) {
            this(deviceId, installId, "");
        }

        public RegistrationResult(String deviceId, String installId, String klinkEgdi) {
            this.deviceId = deviceId;
            this.installId = installId;
            this.klinkEgdi = klinkEgdi == null ? "" : klinkEgdi;
        }
        public String deviceId() { return deviceId; }
        public String installId() { return installId; }
        public String klinkEgdi() { return klinkEgdi; }
        @Override public String toString() { return "RegistrationResult[private]"; }
    }

    public static final class Receipt {
        private final int schema;
        private final int registryRevision;
        private final long generation;
        private final String installationId;

        private Receipt(long generation, Seed seed, int registryRevision) {
            this.schema = SCHEMA;
            this.registryRevision = registryRevision;
            this.generation = generation;
            this.installationId = seed.installationId();
        }
        public int schema() { return schema; }
        public int registryRevision() { return registryRevision; }
        public long generation() { return generation; }
        public String installationId() { return installationId; }
        @Override public String toString() { return "MigrationReceipt[private]"; }
    }

    /** Immutable snapshot: the receipt and active tuple are one storage write. */
    public static final class Snapshot {
        private final int registryRevision;
        private final int migratedFromRevision;
        private final long generation;
        private final int registrationAttempts;
        private final Phase phase;
        private final Origin origin;
        private final Identity active;
        private final Seed seed;
        private final Identity candidate;
        private final Receipt receipt;
        private final String normalSessionId;
        private final String coldSessionId;

        private Snapshot(int registryRevision, int migratedFromRevision, long generation,
                         int registrationAttempts, Phase phase, Origin origin, Identity active,
                         Seed seed, Identity candidate, Receipt receipt,
                         String normalSessionId, String coldSessionId) {
            this.registryRevision = registryRevision;
            this.migratedFromRevision = migratedFromRevision;
            this.generation = generation;
            this.registrationAttempts = registrationAttempts;
            this.phase = phase;
            this.origin = origin;
            this.active = active;
            this.seed = seed;
            this.candidate = candidate;
            this.receipt = receipt;
            this.normalSessionId = normalSessionId;
            this.coldSessionId = coldSessionId;
            boolean revisionValid = registryRevision == REGISTRY_REVISION
                    || isMigratableRevision(registryRevision);
            boolean migrationValid = migratedFromRevision == 0
                    || (isMigratableRevision(migratedFromRevision)
                    && migratedFromRevision < registryRevision
                    && revisionValid);
            if (!revisionValid || !migrationValid
                    || generation <= 0 || phase == null || origin == null || seed == null
                    || registrationAttempts < 0 || registrationAttempts > MAX_REGISTRATION_ATTEMPTS
                    || (phase != Phase.PENDING && registrationAttempts == 0)
                    || !session(normalSessionId) || !session(coldSessionId))
                throw new IllegalArgumentException("Invalid migration state");
            if (phase == Phase.COMMITTED) {
                if (active == null || candidate != null || receipt == null
                        || !active.cdid().equals(seed.cdid())
                        || receipt.schema() != SCHEMA || receipt.registryRevision() != registryRevision
                        || receipt.generation() != generation
                        || !receipt.installationId().equals(seed.installationId()))
                    throw new IllegalArgumentException("Invalid migration receipt");
            } else {
                if (receipt != null
                        || ((phase == Phase.REGISTERED) != (candidate != null))
                        || (candidate != null && !candidate.cdid().equals(seed.cdid())))
                    throw new IllegalArgumentException("Invalid pending migration");
                if (migratedFromRevision == 0) {
                    if ((origin == Origin.LEGACY) != (active != null))
                        throw new IllegalArgumentException("Invalid pending migration");
                } else {
                    if (origin == Origin.LEGACY && active == null)
                        throw new IllegalArgumentException("Invalid pending migration");
                    if (active != null && active.cdid().equals(seed.cdid()))
                        throw new IllegalArgumentException("Invalid pending migration");
                }
            }
        }

        private static Snapshot pending(Identity legacyActive, Seed seed, int registrationAttempts,
                                        String normalSessionId, String coldSessionId) {
            return new Snapshot(REGISTRY_REVISION, 0, 1L, registrationAttempts,
                    Phase.PENDING, legacyActive == null ? Origin.FRESH : Origin.LEGACY,
                    legacyActive, seed, null, null,
                    session(normalSessionId) ? normalSessionId : seed.installationId() + "#1",
                    session(coldSessionId) ? coldSessionId : seed.requestId());
        }
        private Snapshot registrationAttempt() {
            return new Snapshot(registryRevision, migratedFromRevision, nextGeneration(), registrationAttempts + 1,
                    Phase.PENDING, origin, active, seed, null, null, normalSessionId, coldSessionId);
        }
        private Snapshot registered(Identity value) {
            return new Snapshot(registryRevision, migratedFromRevision, nextGeneration(), registrationAttempts,
                    Phase.REGISTERED, origin, active, seed, value, null, normalSessionId, coldSessionId);
        }
        private Snapshot committed() {
            long next = nextGeneration();
            return new Snapshot(registryRevision, migratedFromRevision, next, registrationAttempts,
                    Phase.COMMITTED, origin, candidate, seed, null, new Receipt(next, seed, registryRevision),
                    normalSessionId, coldSessionId);
        }
        private Snapshot rotateForRevision(Seed nextSeed, int reservedAttempts,
                                           String overrideNormal, String overrideCold) {
            if (!needsRevisionMigration()) throw new IllegalStateException("Revision rotation not required");
            String normal = session(overrideNormal) ? overrideNormal : normalSessionId;
            String cold = session(overrideCold) ? overrideCold : coldSessionId;
            Identity previous = active;
            return new Snapshot(REGISTRY_REVISION, registryRevision, nextGeneration(), reservedAttempts,
                    Phase.PENDING, origin, previous, nextSeed, null, null,
                    session(normal) ? normal : nextSeed.installationId() + "#1",
                    session(cold) ? cold : nextSeed.requestId());
        }
        private long nextGeneration() {
            if (generation == Long.MAX_VALUE) throw new IllegalStateException("Invalid migration generation");
            return generation + 1L;
        }
        public int schema() { return SCHEMA; }
        public int registryRevision() { return registryRevision; }
        public int migratedFromRevision() { return migratedFromRevision; }
        public long generation() { return generation; }
        public int registrationAttempts() { return registrationAttempts; }
        public Phase phase() { return phase; }
        public Origin origin() { return origin; }
        public Identity active() { return active; }
        public Seed seed() { return seed; }
        public Identity candidate() { return candidate; }
        public Receipt receipt() { return receipt; }
        public String normalSessionId() { return normalSessionId; }
        public String coldSessionId() { return coldSessionId; }
        private boolean needsRevisionMigration() { return registryRevision != REGISTRY_REVISION; }
        @Override public String toString() { return "MigrationSnapshot[private]"; }
    }

    /**
     * Fixed-slot crash recovery. The complete snapshot is checksummed, fsynced and
     * atomically replaced; backup is made current before primary is replaced.
     * Staging copies are recovery candidates too. A corrupt sole copy fails
     * closed rather than generating a second installation seed.
     */
    public static final class FileStorage implements Storage {
        private static final int MAX_BYTES = 16384;
        private static final ConcurrentHashMap<String, ReentrantLock> MUTEXES = new ConcurrentHashMap<>();
        private final File primary;
        private final File backup;
        private final File staging;
        private final File backupStaging;
        private final File lockFile;
        private final ReentrantLock mutex;

        public FileStorage(File stateFile) {
            if (stateFile == null) throw new IllegalArgumentException("Invalid identity storage");
            try { primary = stateFile.getCanonicalFile(); }
            catch (IOException failure) { throw new IllegalArgumentException("Invalid identity storage"); }
            if (primary.getParentFile() == null) throw new IllegalArgumentException("Invalid identity storage");
            backup = new File(primary.getPath() + ".bak");
            staging = new File(primary.getPath() + ".new");
            backupStaging = new File(primary.getPath() + ".bak.new");
            lockFile = new File(primary.getPath() + ".lck");
            mutex = MUTEXES.computeIfAbsent(primary.getPath(), key -> new ReentrantLock());
        }

        @Override public Lease lock() throws IOException {
            mutex.lock();
            FileChannel channel = null;
            FileLock operatingSystemLock = null;
            try {
                File directory = primary.getParentFile();
                if (!directory.isDirectory() && !directory.mkdirs()) throw storageError();
                channel = new RandomAccessFile(lockFile, "rw").getChannel();
                operatingSystemLock = channel.lock();
                final FileChannel heldChannel = channel;
                final FileLock heldLock = operatingSystemLock;
                final Thread owner = Thread.currentThread();
                return new Lease() {
                    private boolean closed;
                    @Override public synchronized void close() throws IOException {
                        if (closed) return;
                        if (Thread.currentThread() != owner) throw storageError();
                        closed = true;
                        boolean failed = false;
                        try { heldLock.release(); } catch (IOException failure) { failed = true; }
                        try { heldChannel.close(); } catch (IOException failure) { failed = true; }
                        finally { mutex.unlock(); }
                        if (failed) throw storageError();
                    }
                };
            } catch (IOException | RuntimeException failure) {
                if (operatingSystemLock != null) try { operatingSystemLock.release(); } catch (IOException ignored) { }
                if (channel != null) try { channel.close(); } catch (IOException ignored) { }
                mutex.unlock();
                throw storageError();
            }
        }

        @Override public Snapshot load() throws IOException {
            requireLease();
            Copy latest = null;
            java.util.List<Copy> copies = new java.util.ArrayList<>();
            boolean exists = false;
            for (File file : new File[]{primary, backup, staging, backupStaging}) {
                if (!file.exists()) continue;
                exists = true;
                Copy copy = read(file);
                if (copy == null) continue;
                copies.add(copy);
                if (latest == null || copy.state.generation() > latest.state.generation()) latest = copy;
            }
            if (latest == null) {
                if (exists) throw failure("STORAGE_CORRUPT");
                return null;
            }
            for (Copy copy : copies) if (copy.state.generation() == latest.state.generation()
                    && !Arrays.equals(copy.bytes, latest.bytes)) throw failure("STORAGE_CONFLICT");
            // Never overwrite the only newest staging copy while repairing it.
            if (latest.file.equals(backupStaging)) {
                replace(primary, staging, latest.bytes);
                replace(backup, backupStaging, latest.bytes);
            } else {
                replace(backup, backupStaging, latest.bytes);
                replace(primary, staging, latest.bytes);
            }
            discardStaging(staging);
            discardStaging(backupStaging);
            return latest.state;
        }

        @Override public void save(Snapshot snapshot) throws IOException {
            requireLease();
            if (snapshot == null) throw storageError();
            byte[] bytes = encode(snapshot);
            // A failure here leaves the previous active tuple intact in primary;
            // recovery chooses the highest intact generation before any callback.
            replace(backup, backupStaging, bytes);
            replace(primary, staging, bytes);
        }

        private void requireLease() throws IOException {
            if (!mutex.isHeldByCurrentThread()) throw storageError();
        }

        private static void discardStaging(File file) throws IOException {
            if (file.exists() && !file.delete()) throw storageError();
        }

        private static Copy read(File file) throws IOException {
            byte[] bytes;
            try { bytes = readBytes(file); }
            catch (IOException failure) { return null; }
            try {
                JSONObject envelope = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                String payload = envelope.getString("payload");
                String expected = envelope.getString("sha256");
                if (!expected.matches("[0-9a-f]{64}") || !expected.equals(digest(payload.getBytes(StandardCharsets.UTF_8))))
                    return null;
                if (integer(envelope, "format") != 1L) throw failure("UNSUPPORTED_SCHEMA");
                JSONObject value = new JSONObject(payload);
                if (integer(value, "schema") != SCHEMA) throw failure("UNSUPPORTED_SCHEMA");
                int registryRevision = (int) integer(value, "registryRevision");
                if (!supportsRevision(registryRevision)) throw failure("UNSUPPORTED_REGISTRY_REVISION");
                int migratedFromRevision = 0;
                if (value.has("migratedFromRevision")) {
                    Object rawMigration = value.get("migratedFromRevision");
                    if (!(rawMigration instanceof Number)
                            || !rawMigration.toString().matches("[0-9]{1,2}"))
                        return null;
                    migratedFromRevision = Integer.parseInt(rawMigration.toString());
                }
                long generation = integer(value, "generation");
                Phase phase = Phase.valueOf(value.getString("phase"));
                Origin origin = Origin.valueOf(value.getString("origin"));
                // Older v1 snapshots had no counter. A stored candidate already
                // proves registration and must still resume without a callback.
                int registrationAttempts = phase == Phase.PENDING ? 0 : 1;
                if (value.has("registrationAttempts")) {
                    Object attempts = value.get("registrationAttempts");
                    if (!(attempts instanceof Number) || !attempts.toString().matches("[0-9]")) return null;
                    registrationAttempts = Integer.parseInt(attempts.toString());
                }
                JSONObject seedObject = value.getJSONObject("seed");
                Seed seed = new Seed(seedObject.getString("installationId"),
                        seedObject.getString("cdid"), seedObject.getString("requestId"));
                String normalSessionId = seed.installationId() + "#1";
                String coldSessionId = seed.requestId();
                if (value.has("normalSessionId")) {
                    Object raw = value.get("normalSessionId");
                    if (!(raw instanceof String) || !session((String) raw)) return null;
                    normalSessionId = (String) raw;
                }
                if (value.has("coldSessionId")) {
                    Object raw = value.get("coldSessionId");
                    if (!(raw instanceof String) || !session((String) raw)) return null;
                    coldSessionId = (String) raw;
                }
                Identity active = identity(value, "active");
                Identity candidate = identity(value, "candidate");
                Receipt receipt = null;
                if (!value.isNull("receipt")) {
                    JSONObject stored = value.getJSONObject("receipt");
                    if (integer(stored, "schema") != SCHEMA
                            || integer(stored, "registryRevision") != registryRevision
                            || integer(stored, "generation") != generation
                            || !seed.installationId().equals(stored.getString("installationId"))) return null;
                    receipt = new Receipt(generation, seed, registryRevision);
                }
                return new Copy(file, bytes, new Snapshot(registryRevision, migratedFromRevision,
                        generation, registrationAttempts, phase, origin, active, seed, candidate, receipt,
                        normalSessionId, coldSessionId));
            } catch (MigrationException failure) {
                throw failure;
            } catch (JSONException | IllegalArgumentException failure) {
                return null;
            }
        }

        private static long integer(JSONObject value, String key) throws JSONException {
            Object raw = value.get(key);
            if (!(raw instanceof Number) || !raw.toString().matches("[1-9][0-9]{0,18}"))
                throw new IllegalArgumentException("Invalid storage integer");
            return Long.parseLong(raw.toString());
        }

        private static Identity identity(JSONObject value, String key) throws JSONException {
            if (value.isNull(key)) return null;
            JSONObject stored = value.getJSONObject(key);
            return new Identity(stored.getString("deviceId"), stored.getString("installId"),
                    stored.getString("cdid"), stored.optString("klinkEgdi", ""));
        }

        private static JSONObject identity(Identity value) throws JSONException {
            JSONObject stored = new JSONObject().put("deviceId", value.deviceId())
                    .put("installId", value.installId()).put("cdid", value.cdid());
            if (!value.klinkEgdi().isEmpty()) stored.put("klinkEgdi", value.klinkEgdi());
            return stored;
        }

        private static byte[] encode(Snapshot state) throws IOException {
            try {
                JSONObject seed = new JSONObject().put("installationId", state.seed().installationId())
                        .put("cdid", state.seed().cdid()).put("requestId", state.seed().requestId());
                JSONObject value = new JSONObject().put("schema", SCHEMA)
                        .put("registryRevision", state.registryRevision())
                        .put("generation", state.generation()).put("registrationAttempts", state.registrationAttempts())
                        .put("phase", state.phase().name()).put("origin", state.origin().name())
                        .put("seed", seed).put("active", state.active() == null ? JSONObject.NULL : identity(state.active()))
                        .put("candidate", state.candidate() == null ? JSONObject.NULL : identity(state.candidate()));
                if (state.migratedFromRevision() != 0)
                    value.put("migratedFromRevision", state.migratedFromRevision());
                if (state.registryRevision() == REGISTRY_REVISION) {
                    value.put("normalSessionId", state.normalSessionId())
                            .put("coldSessionId", state.coldSessionId());
                }
                Receipt receipt = state.receipt();
                value.put("receipt", receipt == null ? JSONObject.NULL : new JSONObject().put("schema", receipt.schema())
                        .put("registryRevision", receipt.registryRevision()).put("generation", receipt.generation())
                        .put("installationId", receipt.installationId()));
                String payload = value.toString();
                byte[] bytes = new JSONObject().put("format", 1).put("payload", payload)
                        .put("sha256", digest(payload.getBytes(StandardCharsets.UTF_8))).toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_BYTES) throw storageError();
                return bytes;
            } catch (JSONException failure) {
                throw storageError();
            } catch (RuntimeException failure) {
                throw storageError();
            }
        }

        private static byte[] readBytes(File file) throws IOException {
            try (FileInputStream input = new FileInputStream(file); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] block = new byte[1024];
                int count;
                while ((count = input.read(block)) != -1) {
                    if (output.size() + count > MAX_BYTES) throw storageError();
                    output.write(block, 0, count);
                }
                return output.toByteArray();
            }
        }

        private static void replace(File target, File temporary, byte[] bytes) throws IOException {
            try {
                if (target.isFile() && Arrays.equals(readBytes(target), bytes)) return;
            } catch (IOException ignored) { }
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
                output.getFD().sync();
            } catch (IOException failure) { throw storageError(); }
            // Android minSdk24 has Os.rename but not java.nio.file (API26).
            // Reflection keeps the state machine JVM-testable and does not link
            // an unavailable API on Android 24/25. Never delete the old target.
            try {
                String vm = System.getProperty("java.vm.name", "");
                if ("Dalvik".equals(vm) || "ART".equals(vm) || "Android Runtime".equals(vm)) {
                    Class<?> os = Class.forName("android.system.Os");
                    os.getMethod("rename", String.class, String.class).invoke(null, temporary.getPath(), target.getPath());
                } else {
                    // No static link to API26 File.toPath/Files on Android24/25.
                    Class<?> path = Class.forName("java.nio.file.Path");
                    Class<?> option = Class.forName("java.nio.file.CopyOption");
                    Class<?> standard = Class.forName("java.nio.file.StandardCopyOption");
                    Object options = java.lang.reflect.Array.newInstance(option, 2);
                    java.lang.reflect.Array.set(options, 0, standard.getField("ATOMIC_MOVE").get(null));
                    java.lang.reflect.Array.set(options, 1, standard.getField("REPLACE_EXISTING").get(null));
                    Object source = File.class.getMethod("toPath").invoke(temporary);
                    Object destination = File.class.getMethod("toPath").invoke(target);
                    Class.forName("java.nio.file.Files").getMethod("move", path, path, options.getClass())
                            .invoke(null, source, destination, options);
                }
                if (!target.isFile() || !Arrays.equals(readBytes(target), bytes)) throw storageError();
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw storageError();
            }
        }

        private static String digest(byte[] bytes) throws IOException {
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
                StringBuilder output = new StringBuilder(64);
                final char[] alphabet = "0123456789abcdef".toCharArray();
                for (byte value : hash) output.append(alphabet[(value >>> 4) & 15]).append(alphabet[value & 15]);
                return output.toString();
            } catch (java.security.NoSuchAlgorithmException failure) { throw storageError(); }
        }

        private static IOException storageError() { return new IOException("Identity storage unavailable"); }

        private static final class Copy {
            private final File file;
            private final byte[] bytes;
            private final Snapshot state;
            private Copy(File file, byte[] bytes, Snapshot state) {
                this.file = file;
                this.bytes = bytes;
                this.state = state;
            }
        }
    }

    private final Storage storage;
    private final Registrar registrar;
    private final Validator validator;
    private final SeedFactory seeds;

    public DeviceIdentityMigration(Storage storage, Registrar registrar, Validator validator) {
        this(storage, registrar, validator, () -> new Seed(UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString()));
    }

    public DeviceIdentityMigration(Storage storage, Registrar registrar, Validator validator, SeedFactory seeds) {
        if (storage == null || seeds == null) throw new IllegalArgumentException("Invalid migration adapters");
        this.storage = storage;
        this.registrar = registrar;
        this.validator = validator;
        this.seeds = seeds;
    }

    /**
     * A new or legacy install must register and validate before success. A stored
     * committed receipt returns immediately, independently of application version.
     */
    public Identity ensureIdentity(Identity legacyActive) throws MigrationException {
        return ensureIdentity(legacyActive, null, null);
    }

    /**
     * Revision-one installations rotate once to the verified playback profile.
     * The previous identity stays active until the new candidate validates, and
     * its session identifiers are carried into the committed record.
     */
    public Identity ensureIdentity(Identity legacyActive, String normalSessionId, String coldSessionId)
            throws MigrationException {
        try (Lease ignored = storage.lock()) {
            Snapshot state = storage.load();
            boolean registrationReserved = false;
            if (state == null) {
                Seed seed = createSeed();
                // Reserve the first callback in the seed's initial durable write.
                // Missing adapters consume no attempt; retries reserve separately.
                registrationReserved = registrar != null;
                state = Snapshot.pending(legacyActive, seed, registrationReserved ? 1 : 0,
                        normalSessionId, coldSessionId);
                storage.save(state);
            } else if (state.needsRevisionMigration()) {
                int requiredAfterRotation = registrar != null ? 2 : 3;
                if (state.generation() > Long.MAX_VALUE - (1L + requiredAfterRotation))
                    throw failure("STATE");
                Seed next = createSeed();
                if (sameSeed(state.seed(), next)) throw failure("SEED");
                registrationReserved = registrar != null;
                state = state.rotateForRevision(next, registrationReserved ? 1 : 0,
                        normalSessionId, coldSessionId);
                storage.save(state);
            }
            if (state.phase() == Phase.COMMITTED) return state.active();
            int requiredGenerations = state.phase() == Phase.REGISTERED ? 1 : registrationReserved ? 2 : 3;
            if (state.generation() > Long.MAX_VALUE - requiredGenerations) throw failure("STATE");
            if (state.phase() == Phase.PENDING) {
                if (!registrationReserved && state.registrationAttempts() >= MAX_REGISTRATION_ATTEMPTS)
                    throw failure("REGISTER_RETRY_EXHAUSTED");
                if (registrar == null) throw failure("REGISTRAR_UNAVAILABLE");
                if (!registrationReserved) {
                    state = state.registrationAttempt();
                    storage.save(state);
                }
                RegistrationResult registered;
                try { registered = registrar.register(state.seed()); }
                catch (Exception failure) { throw failure("REGISTER"); }
                if (registered == null || !registeredId(registered.deviceId()) || !registeredId(registered.installId()))
                    throw failure("INVALID_REGISTRATION");
                Identity candidate;
                try {
                    candidate = new Identity(registered.deviceId(), registered.installId(),
                            state.seed().cdid(), registered.klinkEgdi());
                } catch (IllegalArgumentException invalid) {
                    throw failure("INVALID_REGISTRATION");
                }
                state = state.registered(candidate);
                storage.save(state);
            }
            Identity active = state.active();
            Identity candidate = state.candidate();
            if (active != null && (active.deviceId().equals(candidate.deviceId())
                    || active.installId().equals(candidate.installId())
                    || active.cdid().equals(candidate.cdid()))) throw failure("CANDIDATE_REUSED");
            if (validator == null) throw failure("VALIDATOR_UNAVAILABLE");
            boolean accepted;
            try { accepted = validator.validate(candidate); }
            catch (Exception failure) { throw failure("VALIDATE"); }
            if (!accepted) throw failure("VALIDATION_PENDING");
            state = state.committed();
            storage.save(state);
            return state.active();
        } catch (MigrationException failure) {
            // A failing lease.close may have attached an arbitrary adapter
            // exception as suppressed. Rebuild the public fixed-code error.
            throw failure(failure.code());
        } catch (IOException failure) {
            throw failure("STORAGE");
        } catch (RuntimeException failure) {
            throw failure("STATE");
        }
    }

    private Seed createSeed() throws MigrationException {
        Seed seed;
        try { seed = seeds.create(); }
        catch (Exception failure) { throw failure("SEED"); }
        if (seed == null) throw failure("SEED");
        return seed;
    }

    private static MigrationException failure(String code) { return new MigrationException(code); }

    private static boolean isMigratableRevision(int revision) {
        for (int value : MIGRATABLE_REVISIONS) if (value == revision) return true;
        return false;
    }

    private static boolean supportsRevision(int revision) {
        return revision == REGISTRY_REVISION || isMigratableRevision(revision);
    }

    private static boolean session(String value) {
        return value != null && !value.isEmpty() && value.length() <= 256
                && value.indexOf('\r') < 0 && value.indexOf('\n') < 0;
    }

    private static boolean sameSeed(Seed first, Seed second) {
        return first.installationId().equals(second.installationId())
                || first.cdid().equals(second.cdid())
                || first.requestId().equals(second.requestId());
    }

    private static boolean registeredId(String value) {
        return value != null && value.matches("[1-9][0-9]{0,19}");
    }

    private static boolean opaqueId(String value) {
        if (value == null || value.isEmpty() || value.length() > 128) return false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character < 0x21 || character > 0x7e) return false;
        }
        return true;
    }
}
