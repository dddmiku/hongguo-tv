package cn.hongguo.tv.cache;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.api.SeasonDiscovery;
import cn.hongguo.tv.api.SeasonMatcher;
import cn.hongguo.tv.api.SeasonMatcher.Metadata;
import cn.hongguo.tv.account.DeviceIdentity;

/** 只读公共季概览；后台线程调用，成功缓存有界，同剧并发共享一次读取。 */
public final class SeasonRepository {
    public interface Source {
        Map<String, Metadata> details(List<String> ids) throws IOException;
        List<Api.Series> search(String query) throws IOException;
        default SeasonDiscovery.Result discover(String query) throws IOException {
            return new SeasonDiscovery.Result(search(query), true, "mobile");
        }
    }
    public interface Clock { long nowMillis(); }
    private static final Clock MONOTONIC = () -> System.nanoTime() / 1000000L;
    private static final State SHARED = new State(128, 600000L, 120000L);
    private final Source source;
    private final Clock clock;
    private final State state;

    public SeasonRepository(Api api) {
        if (api == null) throw new IllegalArgumentException("内容接口不能为空");
        this.source = new Source() {
            @Override public Map<String, Metadata> details(List<String> ids) throws IOException {
                return api.seasonDetails(ids);
            }
            @Override public List<Api.Series> search(String query) throws IOException {
                return api.seasonSearch(query);
            }
            @Override public SeasonDiscovery.Result discover(String query) throws IOException {
                return api.seasonDiscovery(query);
            }
        };
        this.clock = MONOTONIC; this.state = SHARED;
    }

    /** 注入只读边界供离线合约测试；各实例有自己的缓存。 */
    public SeasonRepository(Source source, int capacity, long ttlMillis, long emptyTtlMillis, Clock clock) {
        if (source == null || clock == null) throw new IllegalArgumentException("季信息读取边界不能为空");
        this.source = source; this.clock = clock;
        this.state = new State(Math.max(1, Math.min(256, capacity)),
                Math.max(1, Math.min(3600000L, ttlMillis)), Math.max(1, emptyTtlMillis));
    }

    public static final class Season {
        public final int number, firstEpisode;
        public final Api.Series series;
        private Season(int number, Api.Series series, int firstEpisode) {
            this.number = number; this.series = SeasonMatcher.copySeries(series);
            this.firstEpisode = firstEpisode;
        }
        private Season copy() { return new Season(number, series, firstEpisode); }
    }

    public static final class Overview {
        public final String seriesId, status, source, discoverySource;
        public final List<Season> items;
        public final Season current, next;
        public final boolean ambiguous, complete;
        private Overview(String seriesId, String status, String source, List<Season> items,
                          Season current, Season next, boolean ambiguous) {
            this(seriesId, status, source, items, current, next, ambiguous, true, "mobile");
        }
        private Overview(String seriesId, String status, String source, List<Season> items,
                         Season current, Season next, boolean ambiguous, boolean complete, String discoverySource) {
            this.seriesId = seriesId; this.status = status; this.source = source;
            this.complete = complete; this.discoverySource = discoverySource;
            List<Season> snapshot = new ArrayList<>();
            Season currentCopy = null, nextCopy = null;
            for (Season item : items) {
                Season copy = item.copy(); snapshot.add(copy);
                if (current != null && copy.series.seriesId.equals(current.series.seriesId)) currentCopy = copy;
                if (next != null && copy.series.seriesId.equals(next.series.seriesId)) nextCopy = copy;
            }
            this.items = Collections.unmodifiableList(snapshot);
            this.current = currentCopy; this.next = nextCopy; this.ambiguous = ambiguous;
        }
        private Overview copy() { return new Overview(seriesId, status, source, items, current, next, ambiguous, complete, discoverySource); }
    }

    public Overview overview(String seriesId) throws IOException { return overview(seriesId, false); }

    public Overview overview(String seriesId, boolean refresh) throws IOException {
        checkCanceled(null);
        if (!SeasonMatcher.validId(seriesId)) throw new IOException("剧集标识不正确");
        Flight flight; Entry previous;
        synchronized (state) {
            trimExpired();
            Entry cached = state.values.get(seriesId);
            if (!refresh && cached != null && cached.expires > clock.nowMillis()) return cached.overview.copy();
            previous = cached;
            flight = state.running.get(seriesId);
            if (flight != null) {
                while (!flight.done) {
                    try { state.wait(); }
                    catch (InterruptedException error) {
                        Thread.currentThread().interrupt(); throw new IOException("季信息读取已取消");
                    }
                }
                if (flight.identityNotReady)
                    throw new DeviceIdentity.IdentityNotReadyException(flight.failureReason);
                if (flight.failed) throw SeasonMatcher.unavailable();
                return flight.overview.copy();
            }
            flight = new Flight(); state.running.put(seriesId, flight);
        }
        try {
            Entry collected = collect(seriesId, previous);
            Overview result = collected.overview;
            synchronized (state) {
                trimExpired();
                state.values.put(seriesId, collected);
                while (state.values.size() > state.capacity) state.values.remove(state.values.keySet().iterator().next());
                flight.overview = result.copy();
            }
            return result.copy();
        } catch (DeviceIdentity.IdentityNotReadyException error) {
            synchronized (state) {
                flight.failed = true;
                flight.identityNotReady = true;
                flight.failureReason = error.reason();
            }
            checkCanceled(error);
            throw error;
        } catch (Exception error) {
            synchronized (state) { flight.failed = true; }
            checkCanceled(error instanceof IOException ? (IOException)error : null);
            // 固定诊断不复制上游 body、签名地址或异常原因；失败绝不缓存。
            throw SeasonMatcher.unavailable();
        } finally {
            synchronized (state) {
                flight.done = true; state.running.remove(seriesId); state.notifyAll();
            }
        }
    }

    public void clear() { synchronized (state) { state.values.clear(); } }

    private void trimExpired() {
        long now = clock.nowMillis();
        Iterator<Entry> entries = state.values.values().iterator();
        while (entries.hasNext()) {
            Entry entry = entries.next();
            if (entry.expires <= now && entry.retainUntil <= now) entries.remove();
        }
    }

    private Entry collect(String sid, Entry previous) throws IOException {
        checkCanceled(null);
        Map<String, Metadata> first = source.details(Collections.singletonList(sid));
        checkCanceled(null);
        Metadata current = first == null ? null : first.get(sid);
        if (current == null || !sid.equals(current.series.seriesId)) throw SeasonMatcher.unavailable();
        current = complete(sid, current);
        int index = SeasonMatcher.number(current);
        Season currentSeason = new Season(index, current.series, current.firstEpisode);
        Map<String, Metadata> members = new LinkedHashMap<>(); members.put(sid, current);
        Map<String, Long> deadlines = new HashMap<>(); deadlines.put(sid, clock.nowMillis() + state.ttl);
        Set<String> rejected = new HashSet<>();
        boolean complete = true;
        String discoverySource = "mobile";
        String query = SeasonMatcher.discoveryQuery(SeasonMatcher.parseTitle(current.series.title));
        if (!query.isEmpty()) {
            SeasonDiscovery.Result discovery = source.discover(query);
            checkCanceled(null);
            if (discovery == null) throw SeasonMatcher.unavailable();
            complete = discovery.complete; discoverySource = discovery.source;
            List<String> ids = new ArrayList<>(); Set<String> seen = new HashSet<>(); seen.add(sid);
            for (Api.Series candidate : discovery.candidates) {
                if (candidate != null && SeasonMatcher.validId(candidate.seriesId) && seen.add(candidate.seriesId)) {
                    ids.add(candidate.seriesId);
                    if (ids.size() == 40) break;
                }
            }
            if (!ids.isEmpty()) {
                Map<String, Metadata> details;
                try { checkCanceled(null); details = source.details(ids); checkCanceled(null); }
                catch (DeviceIdentity.IdentityNotReadyException unavailable) { throw unavailable; }
                catch (IOException unavailable) { checkCanceled(unavailable); details = Collections.emptyMap(); complete = false; }
                if (details == null) { details = Collections.emptyMap(); complete = false; }
                for (String candidateId : ids) {
                    checkCanceled(null);
                    try {
                        Metadata candidate = details.get(candidateId);
                        if (candidate == null || !candidateId.equals(candidate.series.seriesId)) {
                            complete = false; continue;
                        }
                        if (SeasonMatcher.needsIdentityDetail(current, candidate)) candidate = readSingle(candidateId);
                        if (SeasonMatcher.matchNumber(current, candidate) <= 0) { rejected.add(candidateId); continue; }
                        candidate = complete(candidateId, candidate);
                        if (SeasonMatcher.matchNumber(current, candidate) <= 0) { rejected.add(candidateId); continue; }
                        members.put(candidateId, candidate); deadlines.put(candidateId, clock.nowMillis() + state.ttl);
                    } catch (DeviceIdentity.IdentityNotReadyException unavailable) { throw unavailable; }
                    catch (IOException unavailable) { checkCanceled(unavailable); complete = false; }
                }
            }
        }
        // Partial refreshes may retain verified public metadata, but never renew its original deadline.
        if (!complete && previous != null) for (Map.Entry<String, Metadata> old : previous.members.entrySet()) {
            String id = old.getKey(); Metadata candidate = old.getValue();
            Long until = previous.deadlines.get(id);
            if (!members.containsKey(id) && !rejected.contains(id) && until != null && until > clock.nowMillis()
                    && SeasonMatcher.matchNumber(current, candidate) > 0 && members.size() < 41) {
                members.put(id, candidate); deadlines.put(id, until);
            }
        }
        List<Season> items = new ArrayList<>();
        for (Metadata member : members.values()) {
            Season item = new Season(SeasonMatcher.number(member), member.series, member.firstEpisode);
            // 预约季可以保留官方身份用于刷新，但不能进入可播季列表；当前季即使尚未开播也保留。
            if (member.series.seriesId.equals(sid) || member.series.episodeCount > 0) items.add(item);
        }
        Collections.sort(items, (left, right) -> Integer.compare(left.number, right.number));
        Set<Integer> numbers = new HashSet<>(); boolean ambiguous = false;
        for (Season item : items) if (!numbers.add(item.number)) ambiguous = true;
        Season next = null;
        if (ambiguous) { items.clear(); items.add(currentSeason); }
        else for (Metadata member : members.values()) {
            if (member.series.episodeCount <= 0) continue;
            if (SeasonMatcher.canAutoAdvance(current, member)) {
                for (Season item : items) if (item.series.seriesId.equals(member.series.seriesId)) next = item;
                break;
            }
        }
        Overview result = new Overview(sid, ambiguous ? "ambiguous" : items.size() > 1 ? "found" : "single",
                current.official() ? "official" : "title", items, currentSeason, next, ambiguous, complete, discoverySource);
        long now = clock.nowMillis();
        long expires = now + (complete && "found".equals(result.status) ? state.ttl : state.emptyTtl);
        for (Long deadline : deadlines.values()) expires = Math.min(expires, deadline);
        return new Entry(expires, result, members, deadlines);
    }

    private Metadata complete(String sid, Metadata metadata) throws IOException {
        if (metadata.series.episodeCount > 0 && metadata.firstEpisode > 0) return metadata;
        // 大批详情有时只有身份字段；只补已匹配成员，不为无关搜索结果拉集列表。
        return readSingle(sid);
    }

    private Metadata readSingle(String sid) throws IOException {
        checkCanceled(null);
        Map<String, Metadata> result = source.details(Collections.singletonList(sid));
        checkCanceled(null);
        Metadata full = result == null ? null : result.get(sid);
        if (full == null || !sid.equals(full.series.seriesId)) {
            throw SeasonMatcher.unavailable();
        }
        return full;
    }

    private static void checkCanceled(IOException error) throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || error instanceof java.io.InterruptedIOException
                && !(error instanceof java.net.SocketTimeoutException))
            throw new java.io.InterruptedIOException("季信息读取已取消");
    }

    private static final class State {
        final int capacity; final long ttl, emptyTtl;
        final LinkedHashMap<String, Entry> values = new LinkedHashMap<>(16, 0.75f, true);
        final Map<String, Flight> running = new HashMap<>();
        State(int capacity, long ttl, long emptyTtl) {
            this.capacity = capacity; this.ttl = ttl; this.emptyTtl = Math.min(ttl, emptyTtl);
        }
    }
    private static final class Entry {
        final long expires, retainUntil; final Overview overview;
        final Map<String, Metadata> members;
        final Map<String, Long> deadlines;
        Entry(long expires, Overview overview, Map<String, Metadata> members, Map<String, Long> deadlines) {
            this.expires = expires; this.overview = overview.copy();
            this.members = new LinkedHashMap<>(members); this.deadlines = new HashMap<>(deadlines);
            long latest = expires; for (Long deadline : deadlines.values()) latest = Math.max(latest, deadline);
            this.retainUntil = latest;
        }
    }
    private static final class Flight {
        boolean done, failed, identityNotReady;
        String failureReason;
        Overview overview;
    }
}
