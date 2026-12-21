package com.jiyue.reader;

import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Share a lookup across visible rows and sheets. Only the main thread owns subscriptions. */
abstract class ResultFieldLoader {
    private final ThreadPoolExecutor workers;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<NovelSearch.Hit, String> resolved = new WeakHashMap<>();
    private final Map<NovelSearch.Hit, Request> pending = new HashMap<>();

    ResultFieldLoader(String name, int concurrency) {
        workers = new ThreadPoolExecutor(concurrency, concurrency, 15L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), task -> new Thread(task, name));
        workers.allowCoreThreadTimeOut(true);
    }

    abstract String inline(NovelSearch.Hit hit);
    abstract String fetch(NovelSearch.Hit hit) throws IOException;

    // Null means untried. An empty result means the lookup finished without a value.
    String known(NovelSearch.Hit hit) {
        String value = inline(hit);
        return value.isEmpty() ? resolved.get(hit) : value;
    }

    boolean isLoading(NovelSearch.Hit hit) { return pending.containsKey(hit); }

    void prioritize(NovelSearch.Hit hit, Executor foreground) {
        Request request = pending.get(hit);
        if (request != null && workers.remove(request.job)) foreground.execute(request.job);
    }

    void subscribe(NovelSearch.Hit hit, Runnable listener) {
        Request request = pending.get(hit);
        if (request == null) {
            request = new Request(hit);
            pending.put(hit, request);
            workers.execute(request.job);
        }
        request.listeners.add(listener);
    }

    void unsubscribe(NovelSearch.Hit hit, Runnable listener) {
        Request request = pending.get(hit);
        if (request == null) return;
        request.listeners.remove(listener);
        if (!request.listeners.isEmpty()) return;
        // ListView may temporarily detach and rebind the same result in a single layout pass.
        main.post(() -> {
            if (pending.get(hit) != request || !request.listeners.isEmpty()) return;
            pending.remove(hit);
            workers.remove(request.job);
            request.job.cancel(true);
        });
    }

    private final class Request implements Runnable {
        final NovelSearch.Hit hit;
        final FutureTask<Void> job = new FutureTask<>(this, null);
        final Set<Runnable> listeners = new LinkedHashSet<>();

        Request(NovelSearch.Hit hit) { this.hit = hit; }

        @Override public void run() {
            String value;
            try {
                value = fetch(hit);
            } catch (IOException | RuntimeException e) {
                value = "";
            }
            String result = value;
            main.post(() -> {
                if (pending.get(hit) != this) return;
                resolved.put(hit, result);
                pending.remove(hit);
                for (Runnable listener : listeners) listener.run();
            });
        }
    }
}
