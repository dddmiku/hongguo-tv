package cn.hongguo.tv.account;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Per-installation identity; candidates are not published before validation and commit. */
public final class DeviceIdentity {
    private static final String PREFS = "hg_device";
    private static final String STATE_FILE = "installation-identity-v1.json";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "hg-installation-identity");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Published published;
    private static volatile FutureTask<Void> attempt;
    private static volatile String diagnostic = "NOT_STARTED";

    private DeviceIdentity() { }

    /** Starts at most one attempt in this process. Never blocks the main thread. */
    public static synchronized void begin(Context context) {
        if (attempt != null) return;
        final Context application = context.getApplicationContext();
        diagnostic = "LOADING";
        attempt = new FutureTask<>(() -> { initialize(application); return null; });
        WORKER.execute(attempt);
    }

    /** Compatibility accessor: no I/O, no wait, no network on the caller thread. */
    public static String[] load(Context context) {
        begin(context);
        Published value = published;
        if (value == null || !value.migrated)
            throw new IllegalStateException("设备身份尚未就绪，请稍后重试");
        return value.tuple.clone();
    }

    /** Waits only on a worker, returning a coherent identity snapshot. */
    public static String[] awaitReady(Context context) throws IOException {
        return awaitSnapshot(context).tuple();
    }

    /**
     * Legacy snapshots are migration state only and never escape to callers.
     * All request paths use the same committed-only boundary as search/playback.
     */
    public static Snapshot awaitSnapshot(Context context) throws IOException {
        return awaitCommitted(context);
    }

    /**
     * Strict read for search and playback: only a committed (migrated) tuple
     * may escape. Background callers wait once for the in-flight migration;
     * timeout/failure/main-thread calls return a fixed retryable error and
     * never fall back to the legacy identity.
     */
    public static Snapshot awaitCommitted(Context context) throws IOException {
        begin(context);
        Published value = published;
        if (value != null && value.migrated) return new Snapshot(value.tuple, true);
        if (Looper.myLooper() == Looper.getMainLooper())
            return committedOrThrow(null, false, value == null ? diagnostic : "MAIN_THREAD");
        FutureTask<Void> task = attempt;
        if (task == null)
            return committedOrThrow(value == null ? null : value.tuple, false, diagnostic);
        try { task.get(35, TimeUnit.SECONDS); }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw interrupted("设备身份等待已取消");
        }
        catch (ExecutionException error) {
            value = published;
            committedOrThrow(value == null ? null : value.tuple,
                    value != null && value.migrated, "INITIALIZE");
            throw unavailable("INITIALIZE");
        }
        catch (TimeoutException error) {
            value = published;
            committedOrThrow(value == null ? null : value.tuple,
                    value != null && value.migrated, "PENDING");
            throw unavailable("PENDING");
        }
        value = published;
        return committedOrThrow(value == null ? null : value.tuple,
                value != null && value.migrated, diagnostic);
    }

    /** Pure boundary used by awaitCommitted/awaitSnapshot and JVM tests. */
    static Snapshot committedOrThrow(String[] tuple, boolean migrated, String reason)
            throws IdentityNotReadyException {
        if (!migrated || tuple == null || tuple.length < 5)
            throw new IdentityNotReadyException(reason);
        return new Snapshot(tuple, true);
    }

    public static boolean isMigrated() {
        Published value = published;
        return value != null && value.migrated;
    }

    /** Fixed stage only; no tuple, account, URL or response material. */
    public static String status() { return diagnostic; }

    static String[] contentIdentity(Context context) {
        String[] value = load(context);
        return new String[]{value[1], value[2]};
    }

    private static void initialize(Context context) {
        final String[] registrationFailure = new String[1];
        try {
            DeviceIdentityMigration.FileStorage files = new DeviceIdentityMigration.FileStorage(
                    new File(context.getNoBackupFilesDir(), STATE_FILE));
            SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String[] legacy = legacy(preferences);
            DeviceIdentityMigration.Snapshot initial;
            try (DeviceIdentityMigration.Lease ignored = files.lock()) { initial = files.load(); }
            String sessionNormal = null, sessionCold = null;
            if (initial != null) {
                boolean sameLegacy = legacy != null && initial.active() != null
                        && legacy[0].equals(initial.active().deviceId())
                        && legacy[1].equals(initial.active().installId())
                        && legacy[2].equals(initial.active().cdid());
                sessionNormal = sameLegacy && session(legacy[3]) ? legacy[3] : initial.normalSessionId();
                sessionCold = sameLegacy && session(legacy[4]) ? legacy[4] : initial.coldSessionId();
                if (initial.phase() == DeviceIdentityMigration.Phase.COMMITTED
                        && initial.registryRevision() == DeviceIdentityMigration.REGISTRY_REVISION) {
                    publish(initial.active(), initial.seed(), sessionNormal, sessionCold);
                    diagnostic = "READY";
                    return;
                }
                if (initial.registryRevision() != DeviceIdentityMigration.REGISTRY_REVISION)
                    diagnostic = "MIGRATING";
            }
            DeviceIdentityMigration.Identity legacyIdentity = initial == null && legacy != null
                    ? new DeviceIdentityMigration.Identity(legacy[0], legacy[1], legacy[2]) : null;
            if (initial == null && legacy != null) {
                sessionNormal = session(legacy[3]) ? legacy[3] : null;
                sessionCold = session(legacy[4]) ? legacy[4] : null;
            }
            final String preservedNormal = sessionNormal, preservedCold = sessionCold;
            DeviceIdentityMigration.Storage storage = new DeviceIdentityMigration.Storage() {
                @Override public DeviceIdentityMigration.Lease lock() throws IOException { return files.lock(); }
                @Override public DeviceIdentityMigration.Snapshot load() throws IOException { return files.load(); }
                @Override public void save(DeviceIdentityMigration.Snapshot state) throws IOException {
                    files.save(state);
                }
            };
            // JSON registration is independent of local native codec libraries;
            // only a null context leaves the registrar unavailable.
            DeviceIdentityMigration.Registrar registrar = DeviceRegistration.isRuntimeAvailable(context)
                    ? DeviceRegistration.registrar(context) : null;
            new DeviceIdentityMigration(storage, withDiagnostics(registrar, registrationFailure), candidate -> {
                diagnostic = "VALIDATING";
                return cn.hongguo.tv.api.Api.validateIdentity(context, candidate);
            }).ensureIdentity(legacyIdentity, preservedNormal, preservedCold);
            DeviceIdentityMigration.Snapshot committed;
            try (DeviceIdentityMigration.Lease ignored = files.lock()) { committed = files.load(); }
            if (committed == null || committed.phase() != DeviceIdentityMigration.Phase.COMMITTED)
                throw unavailable("COMMIT");
            publish(committed.active(), committed.seed(),
                    committed.normalSessionId(), committed.coldSessionId());
            diagnostic = "READY";
        } catch (DeviceIdentityMigration.MigrationException error) {
            diagnostic = (published == null ? "PENDING_" : "LEGACY_")
                    + (registrationFailure[0] == null ? error.code() : registrationFailure[0]);
        } catch (Exception | LinkageError error) {
            diagnostic = published == null ? "PENDING_STORAGE" : "LEGACY_PENDING";
        }
    }

    static DeviceIdentityMigration.Registrar withDiagnostics(
            DeviceIdentityMigration.Registrar registrar, String[] registrationFailure) {
        // The state machine reserves a durable attempt for every non-null callback.
        if (registrar == null) return null;
        return seed -> {
            diagnostic = "REGISTERING";
            try { return registrar.register(seed); }
            catch (DeviceRegistration.RegistrationException error) {
                registrationFailure[0] = "REGISTER_" + error.code();
                throw error;
            }
        };
    }

    /** Only called after revision/validation committed; legacy tuples stay on disk. */
    private static void publish(DeviceIdentityMigration.Identity identity, DeviceIdentityMigration.Seed seed,
                                String normalSessionId, String coldSessionId) {
        String normal = session(normalSessionId) ? normalSessionId : seed.installationId() + "#1";
        String cold = session(coldSessionId) ? coldSessionId : seed.requestId();
        published = new Published(new String[]{identity.deviceId(), identity.installId(), identity.cdid(),
                normal, cold, identity.klinkEgdi()}, true);
    }

    private static String[] legacy(SharedPreferences preferences) {
        String[] tuple = {preferences.getString("device_id", ""), preferences.getString("iid", ""),
                preferences.getString("cdid", ""), preferences.getString("normal_session_id", ""),
                preferences.getString("cold_start_session_id", "")};
        try { new DeviceIdentityMigration.Identity(tuple[0], tuple[1], tuple[2]); }
        catch (IllegalArgumentException error) { return null; }
        return tuple;
    }

    private static boolean session(String value) {
        return value != null && !value.isEmpty() && value.length() <= 256
                && value.indexOf('\r') < 0 && value.indexOf('\n') < 0;
    }

    private static IOException unavailable(String code) { return new IdentityNotReadyException(code); }

    private static InterruptedIOException interrupted(String message) {
        InterruptedIOException error = new InterruptedIOException(message);
        error.initCause(null);
        return error;
    }

    /**
     * Fixed, retryable identity error. The user-facing text is intentionally
     * stable; the safe reason code is available only for diagnostics/tests.
     */
    public static final class IdentityNotReadyException extends IOException {
        private final String reason;

        public IdentityNotReadyException(String reason) {
            super("设备身份初始化中，请重试");
            this.reason = safeReason(reason);
        }

        public String reason() { return reason; }
        public boolean retryable() { return true; }

        private static String safeReason(String value) {
            if (value == null || value.isEmpty() || value.length() > 64) return "PENDING";
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'))
                    return "PENDING";
            }
            return value;
        }
    }

    /** Immutable request context; neither its input nor returned arrays can mutate it. */
    public static final class Snapshot {
        private final String[] tuple;
        private final boolean migrated;
        private Snapshot(String[] tuple, boolean migrated) {
            this.tuple = tuple.clone();
            this.migrated = migrated;
        }
        public String[] tuple() { return tuple.clone(); }
        public boolean migrated() { return migrated; }
        @Override public String toString() { return "IdentitySnapshot[private]"; }
    }

    private static final class Published {
        private final String[] tuple;
        private final boolean migrated;
        private Published(String[] tuple, boolean migrated) { this.tuple = tuple; this.migrated = migrated; }
    }
}
