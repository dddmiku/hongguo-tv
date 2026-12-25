package cn.hongguo.tv.api;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Best-effort host affinity learned from real playback failures.
 *
 * Only official allowlisted hostnames can enter the table. A transport error or
 * gateway failure cools a host for a short bounded interval; a successful
 * response clears its history. Persistence failure must never block or break
 * playback.
 */
final class PlaybackRouteHealth {
    interface Store {
        String read();
        void write(String value);
    }

    interface Clock {
        long nowMillis();
    }

    static final long BASE_COOLDOWN_MS = 60_000L;
    static final long MAX_COOLDOWN_MS = 30 * 60_000L;
    static final int MAX_FAILURES = 6;
    private static final long STALE_MS = 24 * 60 * 60_000L;
    private static final int MAX_ENTRIES = 32;

    private final Store store;
    private final Clock clock;
    private final Map<String, State> states = new LinkedHashMap<>();

    PlaybackRouteHealth(Store store, Clock clock) {
        this.store = store;
        this.clock = clock == null ? System::currentTimeMillis : clock;
        load();
    }

    static PlaybackRouteHealth memory(Clock clock) {
        return new PlaybackRouteHealth(null, clock);
    }

    private static final class State {
        int failures;
        long untilMs;
    }

    synchronized List<String> order(List<String> hosts) {
        if (hosts == null || hosts.isEmpty()) return Collections.emptyList();
        long now = clock.nowMillis();
        final List<IndexedHost> rows = new ArrayList<>(hosts.size());
        for (int index = 0; index < hosts.size(); index++) {
            String host = hosts.get(index);
            State state = states.get(host);
            int failures = state == null ? 0 : state.failures;
            long until = state == null ? 0L : state.untilMs;
            rows.add(new IndexedHost(host, index, failures, until));
        }
        Collections.sort(rows, new Comparator<IndexedHost>() {
            @Override public int compare(IndexedHost left, IndexedHost right) {
                boolean leftCooling = left.untilMs > now;
                boolean rightCooling = right.untilMs > now;
                if (leftCooling != rightCooling) return leftCooling ? 1 : -1;
                if (leftCooling && left.untilMs != right.untilMs) {
                    return left.untilMs < right.untilMs ? -1 : 1;
                }
                if (left.failures != right.failures) {
                    return left.failures < right.failures ? -1 : 1;
                }
                return Integer.compare(left.index, right.index);
            }
        });
        List<String> out = new ArrayList<>(rows.size());
        for (IndexedHost row : rows) out.add(row.host);
        return Collections.unmodifiableList(out);
    }

    synchronized void recordSuccess(String host) {
        if (!PlaybackRouteConfig.validHostName(host)) return;
        if (states.remove(host) != null) persist();
    }

    synchronized void recordFailure(String host) {
        if (!PlaybackRouteConfig.validHostName(host)) return;
        State state = states.get(host);
        if (state == null) {
            state = new State();
            states.put(host, state);
        }
        state.failures = Math.min(MAX_FAILURES, state.failures + 1);
        long delay = BASE_COOLDOWN_MS << Math.min(5, state.failures - 1);
        state.untilMs = clock.nowMillis() + Math.min(MAX_COOLDOWN_MS, delay);
        trim();
        persist();
    }

    synchronized void reset() {
        if (states.isEmpty()) return;
        states.clear();
        persist();
    }

    private void trim() {
        while (states.size() > MAX_ENTRIES) {
            Iterator<String> it = states.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    private void load() {
        if (store == null) return;
        try {
            String raw = store.read();
            if (raw == null || raw.isEmpty()) return;
            JSONObject root = new JSONObject(raw);
            if (root.optInt("version", 0) != 1) return;
            JSONObject hosts = root.optJSONObject("hosts");
            if (hosts == null) return;
            long now = clock.nowMillis();
            for (Iterator<String> it = hosts.keys(); it.hasNext(); ) {
                String host = it.next();
                if (!PlaybackRouteConfig.validHostName(host)) continue;
                JSONObject value = hosts.optJSONObject(host);
                if (value == null) continue;
                Object failuresRaw = value.opt("failures");
                Object untilRaw = value.opt("until");
                if (!(failuresRaw instanceof Number) || failuresRaw instanceof Double
                        || failuresRaw instanceof Float
                        || !(untilRaw instanceof Number) || untilRaw instanceof Double
                        || untilRaw instanceof Float) continue;
                int failures = ((Number) failuresRaw).intValue();
                long until = ((Number) untilRaw).longValue();
                if (failures < 1 || failures > MAX_FAILURES || until < 0) continue;
                if (until + STALE_MS < now) continue;
                State state = new State();
                state.failures = failures;
                state.untilMs = until;
                states.put(host, state);
            }
        } catch (Throwable ignored) {
            states.clear();
        }
    }

    private void persist() {
        if (store == null) return;
        try {
            JSONObject hosts = new JSONObject();
            for (Map.Entry<String, State> entry : states.entrySet()) {
                hosts.put(entry.getKey(), new JSONObject()
                        .put("failures", entry.getValue().failures)
                        .put("until", entry.getValue().untilMs));
            }
            store.write(new JSONObject().put("version", 1).put("hosts", hosts).toString());
        } catch (Throwable ignored) {
            // Learning is advisory; playback must continue with in-memory state.
        }
    }

    private static final class IndexedHost {
        final String host;
        final int index;
        final int failures;
        final long untilMs;

        IndexedHost(String host, int index, int failures, long untilMs) {
            this.host = host;
            this.index = index;
            this.failures = failures;
            this.untilMs = untilMs;
        }
    }
}
