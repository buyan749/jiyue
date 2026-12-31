package com.jiyue.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 进程内共享请求。订阅、状态变更和结果提交均在主线程执行。 */
final class DiscoverRepository {
    private static DiscoverRepository instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, ThreadPoolExecutor> lists = new HashMap<>();
    private final Map<String, ThreadPoolExecutor> details = new HashMap<>();
    private final Map<String, ThreadPoolExecutor> covers = new HashMap<>();
    private final ThreadPoolExecutor disk = workers("jiyue-rank-cache", 1);
    private final DiscoverCache cache;
    private final Map<String, RankProvider> providers = new LinkedHashMap<>();
    private final Map<RankQuery, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<RankQuery> attempted = ConcurrentHashMap.newKeySet();
    private RankQuery pinned;
    private final Map<String, Lookup<RankBook>> detailJobs = new HashMap<>();
    private final Map<String, Lookup<Bitmap>> coverJobs = new HashMap<>();
    private final LruCache<String, RankBook> knownDetails = new LruCache<>(100);
    private final LruCache<String, Bitmap> knownCovers = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };

    static DiscoverRepository get(Context context) {
        if (instance == null) {
            instance = new DiscoverRepository(new DiscoverCache(context.getApplicationContext().getCacheDir()),
                    RankProvider.builtIns());
        }
        return instance;
    }

    DiscoverRepository(DiscoverCache cache, List<RankProvider> providers) {
        this.cache = cache;
        for (RankProvider provider : providers) {
            this.providers.put(provider.id(), provider);
            lists.put(provider.id(), workers("jiyue-rank-" + provider.id(), 2, 16));
        }
    }

    private static ThreadPoolExecutor workers(String name, int concurrency) {
        return workers(name, concurrency, Integer.MAX_VALUE);
    }

    private static ThreadPoolExecutor workers(String name, int concurrency, int capacity) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(concurrency, concurrency, 15, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(capacity), task -> new Thread(task, name));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    List<RankProvider> providers() { return new ArrayList<>(providers.values()); }

    private RankQuery normalize(RankQuery query) {
        RankProvider provider = providers.get(query.providerId);
        for (RankBoard board : provider.catalog()) {
            if (!board.id.equals(query.boardId)) continue;
            Map<String, String> filters = new LinkedHashMap<>(query.filters);
            for (RankFilter filter : board.filters) {
                filters.putIfAbsent(filter.id, filter.options.keySet().iterator().next());
            }
            return new RankQuery(query.providerId, query.boardId, filters);
        }
        throw new IllegalArgumentException("未知榜单");
    }

    static final class State {
        final List<RankBook> books;
        final List<RankFilter> filters;
        final boolean hasMore;
        final boolean loading;
        final boolean paging;
        final boolean empty;
        final String error;

        State(Entry entry) {
            books = entry.page.books;
            filters = entry.page.filters;
            hasMore = entry.page.nextCursor != null;
            loading = entry.job != null;
            paging = entry.paging;
            empty = entry.empty;
            error = entry.error;
        }
    }

    private final class Entry {
        final RankQuery query;
        final Set<Consumer<State>> listeners = new LinkedHashSet<>();
        final Set<String> cursors = new HashSet<>();
        RankPage page;
        Future<?> job;
        long generation;
        boolean paging;
        boolean empty;
        String error = "";

        Entry(RankQuery query) {
            this.query = query;
            List<RankFilter> filters = Collections.emptyList();
            for (RankBoard board : providers.get(query.providerId).catalog()) {
                if (board.id.equals(query.boardId)) filters = board.filters;
            }
            page = new RankPage(Collections.emptyList(), null, filters);
        }

        void publish() {
            State state = new State(this);
            for (Consumer<State> listener : new ArrayList<>(listeners)) listener.accept(state);
        }

        void loadCache() {
            job = disk.submit(() -> {
                RankPage cached = cache.load(query);
                main.post(() -> {
                    if (entries.get(query) != this) return;
                    if (cached != null) {
                        page = cached;
                        empty = cached.books.isEmpty();
                    }
                    job = null;
                    if (!attempted.contains(query)) request(false);
                    else {
                        if (cached == null) error = "暂无缓存，请刷新";
                        publish();
                        trim();
                    }
                });
            });
        }

        void request(boolean more) {
            if (job != null) return;
            long request = ++generation;
            String cursor = more ? page.nextCursor : null;
            if (more && cursor == null) return;
            paging = more;
            error = "";
            RankPage previous = page;
            Set<String> seen = new HashSet<>(cursors);
            RankProvider provider = providers.get(query.providerId);
            try {
                job = lists.get(query.providerId).submit(() -> {
                    if (!begin(request)) return;
                    try {
                        RankPage result = provider.loadPage(query, cursor);
                        RankPage merged = combine(result, more ? previous : null, seen);
                        main.post(() -> finish(request, merged, cursor, ""));
                    } catch (IOException | RuntimeException e) {
                        main.post(() -> finish(request, null, cursor, "加载失败，请重试"));
                    }
                });
            } catch (RejectedExecutionException full) {
                error = "该来源请求繁忙，请重试";
            }
            publish();
        }

        private synchronized boolean begin(long request) {
            if (request != generation) return false;
            attempted.add(query);
            return true;
        }

        synchronized void cancelJob() {
            if (job == null) return;
            generation++;
            job.cancel(true);
            if (job instanceof Runnable) lists.get(query.providerId).remove((Runnable) job);
            job = null;
        }

        RankPage combine(RankPage result, RankPage previous, Set<String> seen) throws IOException {
            Map<String, RankBook> unique = new LinkedHashMap<>();
            if (previous != null) {
                for (RankBook book : previous.books) unique.put(book.key(), book);
            }
            int before = unique.size();
            for (RankBook book : result.books) {
                if (!query.providerId.equals(book.providerId) || book.rank <= 0 || book.id.isEmpty()) {
                    throw new IOException("作品信息无效");
                }
                unique.putIfAbsent(book.key(), book);
            }
            if (before == unique.size() && (previous != null || result.nextCursor != null)) {
                throw new IOException("未取得新作品");
            }
            String next = result.nextCursor;
            if (next != null && (next.isEmpty() || previous != null && (next.equals(previous.nextCursor)
                    || seen.contains(next)))) throw new IOException("榜单分页重复");
            return new RankPage(new ArrayList<>(unique.values()), next, result.filters);
        }

        void finish(long request, RankPage result, String cursor, String failure) {
            if (entries.get(query) != this || request != generation) return;
            job = null;
            error = failure;
            if (result != null) {
                empty = result.books.isEmpty();
                if (cursor == null) cursors.clear();
                else cursors.add(cursor);
                page = result;
                disk.execute(() -> cache.save(query, result));
            }
            publish();
            trim();
        }
    }

    Runnable observe(RankQuery query, Consumer<State> listener) {
        RankQuery key = normalize(query);
        Entry entry = entries.get(key);
        if (entry == null) {
            entry = new Entry(key);
            entries.put(key, entry);
            entry.loadCache();
        }
        Entry observed = entry;
        observed.listeners.add(listener);
        listener.accept(new State(observed));
        return () -> {
            observed.listeners.remove(listener);
            trim();
        };
    }

    void refresh(RankQuery query) {
        Entry entry = entries.get(normalize(query));
        if (entry == null) return;
        if (entry.paging) entry.cancelJob();
        entry.request(false);
    }

    void more(RankQuery query) {
        Entry entry = entries.get(normalize(query));
        if (entry != null) entry.request(true);
    }

    private void trim() {
        if (entries.size() <= 8) return;
        for (Entry entry : new ArrayList<>(entries.values())) {
            if (entry.job == null && entry.listeners.isEmpty() && !entry.query.equals(pinned)) {
                entries.remove(entry.query);
            }
            if (entries.size() <= 8) break;
        }
    }

    void pin(RankQuery query) {
        pinned = query == null ? null : normalize(query);
        trim();
    }

    void retainForReading(RankQuery query) {
        pin(query);
        Entry entry = entries.get(pinned);
        if (entry == null || entry.page.books.isEmpty() || entry.job == null) return;
        // 保留当前不可变页面及其游标，阅读期间到达的响应不能替换已保存的滚动锚点。
        entry.cancelJob();
        entry.paging = false;
        entry.publish();
    }

    void cancel(String providerId) {
        for (Entry entry : new ArrayList<>(entries.values())) {
            if (!entry.query.providerId.equals(providerId)) continue;
            entries.remove(entry.query);
            entry.cancelJob();
            entry.listeners.clear();
        }
        cancelLookups(providerId, detailJobs);
        cancelLookups(providerId, coverJobs);
    }

    private <T> void cancelLookups(String providerId, Map<String, Lookup<T>> jobs) {
        for (Lookup<T> job : new ArrayList<>(jobs.values())) {
            if (!providerId.equals(job.book.providerId)) continue;
            job.cancel();
        }
    }

    private final class Lookup<T> {
        final RankBook book;
        final Map<String, Lookup<T>> jobs;
        final Set<Consumer<T>> listeners = new LinkedHashSet<>();
        ThreadPoolExecutor executor;
        Future<?> future;

        Lookup(RankBook book, Map<String, Lookup<T>> jobs) {
            this.book = book;
            this.jobs = jobs;
            jobs.put(book.key(), this);
        }

        void start(Map<String, ThreadPoolExecutor> pools, String name, int concurrency, Runnable work) {
            executor = pools.computeIfAbsent(book.providerId, id -> workers(name + "-" + id, concurrency, 16));
            try {
                future = executor.submit(work);
            } catch (RejectedExecutionException full) {
                finish(null, () -> {});
            }
        }

        void cancel() {
            jobs.remove(book.key());
            listeners.clear();
            if (future == null) return;
            future.cancel(true);
            if (future instanceof Runnable) executor.remove((Runnable) future);
        }

        Runnable subscribe(Consumer<T> listener) {
            listeners.add(listener);
            return () -> {
                listeners.remove(listener);
                if (!listeners.isEmpty() || jobs.get(book.key()) != this) return;
                cancel();
            };
        }

        void finish(T result, Runnable save) {
            main.post(() -> {
                if (jobs.get(book.key()) != this) return;
                jobs.remove(book.key());
                if (result != null) save.run();
                for (Consumer<T> listener : new ArrayList<>(listeners)) listener.accept(result);
                listeners.clear();
            });
        }
    }

    Runnable observeDetail(RankBook book, boolean refresh, Consumer<RankBook> listener) {
        RankBook known = knownDetails.get(book.key());
        if (known != null && !refresh) {
            listener.accept(book.merge(known));
            return () -> {};
        }
        Lookup<RankBook> pending = detailJobs.get(book.key());
        if (pending == null) {
            Lookup<RankBook> job = new Lookup<>(book, detailJobs);
            pending = job;
            job.start(details, "jiyue-rank-detail", 2, () -> {
                RankBook cached = cache.detail(book);
                try {
                    RankBook result = cached != null && !refresh ? cached
                            : providers.get(book.providerId).loadDetail(book);
                    job.finish(result, () -> {
                        knownDetails.put(book.key(), result);
                        if (result != cached) disk.execute(() -> cache.saveDetail(result));
                    });
                } catch (IOException | RuntimeException e) {
                    job.finish(cached, () -> knownDetails.put(book.key(), cached));
                }
            });
        }
        return pending.subscribe(result -> listener.accept(result == null ? null : book.merge(result)));
    }

    Runnable observeCover(RankBook book, Consumer<Bitmap> listener) {
        Bitmap known = knownCovers.get(book.key());
        if (known != null || book.cover.isEmpty()) {
            listener.accept(known);
            return () -> {};
        }
        Lookup<Bitmap> pending = coverJobs.get(book.key());
        if (pending == null) {
            Lookup<Bitmap> job = new Lookup<>(book, coverJobs);
            pending = job;
            job.start(covers, "jiyue-rank-cover", 3, () -> {
                try {
                    byte[] cached = cache.cover(book);
                    Bitmap bitmap = cached == null ? null : CoverThumbnail.decode(cached);
                    if (bitmap != null) {
                        job.finish(bitmap, () -> knownCovers.put(book.key(), bitmap));
                        return;
                    }
                    byte[] bytes = providers.get(book.providerId).loadCover(book);
                    Bitmap result = CoverThumbnail.decode(bytes);
                    job.finish(result, () -> {
                        knownCovers.put(book.key(), result);
                        disk.execute(() -> cache.saveCover(book, bytes));
                    });
                } catch (IOException | RuntimeException e) {
                    job.finish(null, () -> {});
                }
            });
        }
        return pending.subscribe(listener);
    }
}
