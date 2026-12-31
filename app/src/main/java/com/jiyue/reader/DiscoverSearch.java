package com.jiyue.reader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class DiscoverSearch {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    private Results active;

    DiscoverSearch(Context context) {
        app = context.getApplicationContext();
    }

    void cancel() {
        if (active != null) active.cancel();
        active = null;
        if (worker != null) worker.interrupt();
        worker = null;
    }

    void detailFinished(RankBook book) {
        if (active != null) active.detailFinished(book);
    }

    void search(RankBook book, boolean detailPending, Consumer<List<NovelSearch.Hit>> exact,
                Consumer<List<NovelSearch.Hit>> alternatives, Consumer<String> error) {
        cancel();
        Results request = new Results(book, detailPending, exact, alternatives, error);
        active = request;
        worker = new Thread(() -> {
            try {
                List<NovelSearch.Source> sources = NovelSearch.loadSources(app);
                NovelSearch.Report result = new NovelSearch().aggregate(sources, book.title,
                        partial -> main.post(() -> request.receive(partial, false)));
                main.post(() -> {
                    if (active != request) return;
                    worker = null;
                    request.receive(result, true);
                });
            } catch (IOException | RuntimeException e) {
                main.post(() -> {
                    if (active != request) return;
                    worker = null;
                    request.cancel();
                    error.accept("搜索失败，请重试");
                });
            }
        }, "jiyue-discover-search");
        worker.start();
    }

    /** 详情与搜索结果均在主线程交付。作者待补时保留最新报告，避免提前进入同名确认。 */
    static final class Results {
        private final Consumer<List<NovelSearch.Hit>> exact, alternatives;
        private final Consumer<String> error;
        private RankBook book;
        private NovelSearch.Report report;
        private boolean waitingForAuthor, finished, cancelled;

        Results(RankBook book, boolean detailPending, Consumer<List<NovelSearch.Hit>> exact,
                Consumer<List<NovelSearch.Hit>> alternatives, Consumer<String> error) {
            this.book = book;
            waitingForAuthor = detailPending && OnlineSourceSwitch.normalize(book.author).isEmpty();
            this.exact = exact;
            this.alternatives = alternatives;
            this.error = error;
        }

        void cancel() {
            cancelled = true;
            report = null;
        }

        void detailFinished(RankBook latest) {
            if (cancelled || !waitingForAuthor) return;
            if (latest != null && latest.key().equals(book.key())) book = latest;
            waitingForAuthor = false;
            deliver();
        }

        void receive(NovelSearch.Report report, boolean finished) {
            if (cancelled) return;
            this.report = report;
            this.finished = finished;
            deliver();
        }

        private void deliver() {
            if (report == null || waitingForAuthor) return;
            List<NovelSearch.Hit> found = match(book, report, true);
            if (!found.isEmpty()) {
                exact.accept(found);
            } else if (finished) {
                List<NovelSearch.Hit> sameTitle = match(book, report, false);
                if (!sameTitle.isEmpty()) alternatives.accept(sameTitle);
                else if (report.attempted == 0) error.accept("请在书源管理中启用书源");
                else if (report.sourceStates.stream().allMatch(s -> s.status == NovelSearch.SourceStatus.FAILED)) {
                    error.accept("所有书源搜索失败，请重试");
                } else error.accept("没有找到同名作品");
            }
            if (finished) cancel();
        }
    }

    static List<NovelSearch.Hit> match(RankBook book, NovelSearch.Report report, boolean exact) {
        String title = OnlineSourceSwitch.normalize(book.title);
        String author = OnlineSourceSwitch.normalize(book.author);
        Map<String, NovelSearch.Hit> result = new LinkedHashMap<>();
        for (NovelSearch.Hit hit : report.hits) {
            if (title.isEmpty() || !title.equals(OnlineSourceSwitch.normalize(hit.title))) continue;
            if (exact && (author.isEmpty() || !author.equals(OnlineSourceSwitch.normalize(hit.author)))) continue;
            result.putIfAbsent(hit.source.id + "\n" + hit.url, hit);
        }
        return new ArrayList<>(result.values());
    }
}
