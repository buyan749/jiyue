package com.jiyue.reader;

import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class EditionPicker {
    private final Context context;
    private final ReadingSettings appearance;
    private final OnlineResultsView.ReadAction read;
    private final ResultIntroLoader intros = ResultIntroLoader.SHARED;
    private ActionSheet details;
    private static final ExecutorService PREVIEWS = Executors.newFixedThreadPool(2,
            task -> new Thread(task, "jiyue-book-preview"));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final LruCache<NovelSearch.Hit, String> previewCache = new LruCache<>(16);
    private Future<?> previewTask;
    private NovelSearch.Hit waitingPreview;
    private Runnable previewListener;
    private int previewVersion;

    EditionPicker(Context context, ReadingSettings appearance, OnlineResultsView.ReadAction read) {
        this.context = context;
        this.appearance = appearance;
        this.read = read;
    }

    void close() {
        cancelPreview();
        if (details != null) details.dismiss();
    }

    void show(List<NovelSearch.Hit> initial) {
        close();
        NovelSearch.Hit first = initial.get(0);
        ActionSheet sheet = new ActionSheet(context, appearance, first.title);
        Context c = sheet.getContext();
        LinearLayout panel = Ui.column(c);
        if (!first.author.isEmpty()) {
            panel.addView(Ui.text(c, "作者 · " + first.author, 14, appearance.panelInk(186)));
            Ui.gap(panel, 8);
        }
        BookPreviewView preview = new BookPreviewView(c, appearance);
        panel.addView(preview, Ui.MATCH, Ui.WRAP);
        Ui.gap(panel, 16);
        TextView heading = Ui.text(c, "选择书源", 15, appearance.panelText());
        Ui.bold(heading);
        panel.addView(heading);
        Ui.gap(panel, 8);
        EditionChoicesView choices = new EditionChoicesView(sheet, appearance, chosen -> {
            if (!sheet.isShowing()) return;
            loadPreview(sheet, preview, chosen);
            sheet.getButton(DialogInterface.BUTTON_POSITIVE).setText(EditionChoicesView.readLabel(c, chosen));
        });
        panel.addView(choices);
        details = sheet;
        choices.add(initial);
        sheet.content(panel);
        sheet.action(DialogInterface.BUTTON_NEGATIVE, "返回", null);
        sheet.action(DialogInterface.BUTTON_POSITIVE, choices.readLabel(), () -> choices.read(read));
        sheet.setOnDismissListener(dialog -> {
            choices.release();
            if (details == sheet) {
                cancelPreview();
                details = null;
            }
        });
        sheet.show();
        loadPreview(sheet, preview, first);
    }

    private void loadPreview(ActionSheet sheet, BookPreviewView preview, NovelSearch.Hit hit) {
        if (preview.getTag() == hit) return;
        preview.setTag(hit);
        cancelPreview();
        String cached = previewCache.get(hit);
        if (cached != null) {
            preview.setPreview(cached);
            return;
        }
        String known = intros.known(hit);
        if (known != null && !known.isEmpty()) {
            preview.setPreview(known);
            if (NovelSearch.abbreviatedIntro(hit.intro)) {
                fetchPreview(sheet, preview, hit, previewVersion, known);
            }
            return;
        }
        preview.setLoading();
        int version = previewVersion;
        if (intros.isLoading(hit)) {
            waitingPreview = hit;
            previewListener = () -> {
                if (previewVersion != version || !sheet.isShowing()) return;
                waitingPreview = null;
                previewListener = null;
                String result = intros.known(hit);
                if (result != null && !result.isEmpty()) preview.setPreview(result);
                else fetchPreview(sheet, preview, hit, version, "");
            };
            intros.subscribe(hit, previewListener);
            intros.prioritize(hit, PREVIEWS);
            return;
        }
        fetchPreview(sheet, preview, hit, version, "");
    }

    private void fetchPreview(ActionSheet sheet, BookPreviewView preview, NovelSearch.Hit hit, int version,
                              String existing) {
        previewTask = PREVIEWS.submit(() -> {
            String text;
            try {
                NovelSearch web = new NovelSearch();
                text = existing.isEmpty() ? NovelDownloader.preview(web, hit) : web.detailIntro(hit);
            } catch (IOException | RuntimeException e) {
                text = "";
            }
            String result = text;
            MAIN.post(() -> {
                if (previewVersion != version || !sheet.isShowing()) return;
                previewTask = null;
                if (existing.isEmpty()) {
                    if (!result.isEmpty()) previewCache.put(hit, result);
                    preview.setPreview(result);
                } else if (!result.isEmpty() && !result.equals(existing)
                        && (result.length() > existing.length()
                        || result.startsWith(existing.replaceFirst("[.…⋯]+$", "").trim()))) {
                    previewCache.put(hit, result);
                    preview.replacePreview(result);
                }
            });
        });
    }

    private void cancelPreview() {
        previewVersion++;
        if (waitingPreview != null) {
            intros.unsubscribe(waitingPreview, previewListener);
            waitingPreview = null;
            previewListener = null;
        }
        if (previewTask != null) {
            previewTask.cancel(true);
            previewTask = null;
        }
    }

}
