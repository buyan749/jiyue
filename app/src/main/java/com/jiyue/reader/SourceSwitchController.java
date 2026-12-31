package com.jiyue.reader;

import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** A shelf change or a failed navigation. Only the current attempt may switch the book. */
final class SourceSwitchController {
    private final Context context;
    private final Context app;
    private final ReadingSettings settings;
    private Book original;
    private int chapter, offset;
    private final float fraction;
    private final Runnable retry;
    private final Consumer<ReadingStart> open;
    private final Handler main = new Handler(Looper.getMainLooper());
    private OnlineSourceSwitch.Editions editions;
    private ActionSheet sheet;
    private Thread worker;
    private boolean closed;

    SourceSwitchController(Context context, ReadingSettings settings, Consumer<ReadingStart> open) {
        this(context, settings, null, 0, 0, -1f, null, open);
    }

    SourceSwitchController(Context context, ReadingSettings settings, Book original,
                           int chapter, int offset, float fraction, Runnable retry, Consumer<ReadingStart> open) {
        this.context = context;
        app = context.getApplicationContext();
        this.settings = settings;
        this.original = original;
        this.chapter = chapter;
        this.offset = offset;
        this.fraction = fraction;
        this.retry = retry;
        this.open = open;
    }

    void show(String error) {
        run(null, "无法读取备用书源。", () -> {
            OnlineSourceSwitch.Editions editions = new OnlineSourceSwitch.Editions(original);
            return () -> showError(error, editions);
        });
    }

    void showFromShelf(String id) {
        ActionSheet waiting = new ActionSheet(context, settings, "正在读取书源");
        run(waiting, "无法读取书源。", () -> {
            Book book = Book.load(app, id);
            Library library = new Library(app);
            int resume = library.resumeChapter(book);
            int position = library.offset(id);
            OnlineSourceSwitch.Editions available =
                    new OnlineSourceSwitch.Editions(book, NovelSearch.loadSources(app));
            return () -> {
                original = book;
                chapter = resume;
                offset = position;
                editions = available;
                chooseSource();
            };
        });
    }

    private void showError(String error, OnlineSourceSwitch.Editions editions) {
        this.editions = editions;
        String source = editions.current == null ? "当前书源" : SourceDisplayName.of(context, editions.current);
        sheet = new ActionSheet(context, settings, "本章读取失败");
        sheet.message(source + "读取失败。\n" + SourceDisplayName.message(error) + "\n保留当前书源，或由你选择另一个书源。");
        sheet.action(DialogInterface.BUTTON_NEGATIVE, "保留当前书源", null);
        sheet.action(DialogInterface.BUTTON_NEUTRAL, "重试当前书源", () -> {
            if (!closed) retry.run();
        });
        if (!editions.alternatives.isEmpty()) {
            sheet.action(DialogInterface.BUTTON_POSITIVE, "选择书源", this::chooseSource);
        }
        sheet.show();
    }

    private void chooseSource() {
        if (closed) return;
        ActionSheet picker = new ActionSheet(context, settings, "选择同书书源");
        sheet = picker;
        List<NovelSearch.Hit> choices = new ArrayList<>();
        if (editions.current != null) choices.add(editions.current);
        int current = choices.isEmpty() ? -1 : 0;
        choices.addAll(editions.alternatives);
        Runnable refresh = LatestChapters.SHARED.choices(picker, choices, current, selected -> {
            NovelSearch.Hit hit = choices.get(selected);
            String name = SourceDisplayName.forHits(context, choices).get(hit.source);
            ActionSheet waiting = new ActionSheet(context, settings, "正在检查书源");
            waiting.message(name + "\n正在读取目录并验证匹配章节…");
            run(waiting, "无法读取备用书源。", name, () -> {
                OnlineSourceSwitch.CandidateBook candidate =
                        OnlineSourceSwitch.inspect(app, original, chapter, hit);
                if (candidate.matchingChapters.size() == 1) {
                    return verify(candidate, candidate.matchingChapters.get(0));
                }
                return () -> chooseChapter(candidate, name);
            });
        }, () -> {
            if (sheet == picker) cancelWorker();
        });
        picker.action(DialogInterface.BUTTON_NEGATIVE, "取消", null);
        if (editions.unsearched.isEmpty()) {
            if (editions.alternatives.isEmpty()) picker.setTitle("暂无其他可用书源");
        } else if (!editions.alternatives.isEmpty()) {
            picker.action(DialogInterface.BUTTON_POSITIVE, "搜索更多书源", null);
            picker.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                v.setVisibility(android.view.View.GONE);
                discover(picker, choices, refresh);
            });
        }
        picker.show();
        if (editions.alternatives.isEmpty() && !editions.unsearched.isEmpty()) discover(picker, choices, refresh);
    }

    private void discover(ActionSheet picker, List<NovelSearch.Hit> choices, Runnable refresh) {
        picker.setTitle("正在查找同书书源…");
        run(null, "搜索书源失败。", () -> {
            Thread request = Thread.currentThread();
            editions.discover(original.title, hit -> main.post(() -> {
                if (worker != request || !picker.isShowing()) return;
                editions.alternatives.add(hit);
                choices.add(hit);
                refresh.run();
            }));
            return () -> {
                if (!picker.isShowing()) return;
                editions.unsearched.clear();
                picker.setTitle(editions.alternatives.isEmpty() ? "未找到其他可用书源" : "选择同书书源");
            };
        });
    }

    private void chooseChapter(OnlineSourceSwitch.CandidateBook candidate, String name) {
        String[] labels = new String[candidate.book.chapterCount()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = SourceDisplayName.message(candidate.book.chapterTitle(i)) + "  ·  目录第 " + (i + 1) + " 章";
        }
        sheet = new ActionSheet(context, settings, "选择对应章节");
        sheet.accessory(Ui.text(sheet.getContext(), name, 14, settings.panelInk(190)));
        sheet.choices(labels, selected -> {
            ActionSheet waiting = new ActionSheet(context, settings, "正在验证章节");
            waiting.message(name + "\n正文验证通过后才会切换阅读位置。");
            run(waiting, "所选章节无法读取。", name, () -> verify(candidate, selected));
        });
        sheet.show();
    }

    private Runnable verify(OnlineSourceSwitch.CandidateBook candidate, int selected) throws IOException {
        ReadingStart start = OnlineSourceSwitch.verify(original, candidate, selected, offset, fraction,
                editions.alternatives);
        return () -> open.accept(start);
    }

    private void showFailure(String detail) {
        if (sheet != null && sheet.isShowing()) sheet.dismiss();
        sheet = new ActionSheet(context, settings, "换源失败");
        sheet.message(SourceDisplayName.message(detail) + "\n原书和阅读位置已保留。");
        sheet.action(DialogInterface.BUTTON_NEGATIVE, retry == null ? "返回书架" : "返回原文", null);
        if (editions != null && !editions.alternatives.isEmpty()) {
            sheet.action(DialogInterface.BUTTON_POSITIVE, "再选书源", this::chooseSource);
        }
        sheet.show();
    }

    /** Do file/network work off the UI thread and return only the next UI action. */
    private interface Check { Runnable execute() throws IOException; }

    private void run(ActionSheet waiting, String fallback, Check check) {
        run(waiting, fallback, "", check);
    }

    private void run(ActionSheet waiting, String fallback, String name, Check check) {
        if (closed) return;
        cancelWorker();
        Thread request = new Thread(() -> {
            Runnable next;
            try {
                next = check.execute();
            } catch (IOException | RuntimeException e) {
                String detail = e.getMessage();
                String message = detail == null || detail.isEmpty() ? fallback : detail;
                next = () -> showFailure(name.isEmpty() ? message : name + "\n" + message);
            }
            Thread completed = Thread.currentThread();
            Runnable deliver = next;
            main.post(() -> {
                if (worker != completed) return;
                worker = null;
                if (waiting != null) {
                    if (!waiting.isShowing()) return;
                    waiting.dismiss();
                }
                deliver.run();
            });
        }, "jiyue-source-check");
        worker = request;
        if (waiting != null) {
            sheet = waiting;
            waiting.setOnDismissListener(dialog -> {
                if (worker == request) cancelWorker();
            });
            waiting.show();
        }
        request.start();
    }

    private void cancelWorker() {
        if (worker != null) worker.interrupt();
        worker = null;
    }

    void close() {
        closed = true;
        cancelWorker();
        if (sheet != null) sheet.dismiss();
    }
}
