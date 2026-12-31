package com.jiyue.reader;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class DiscoverBookSheet {
    private enum Step { INITIAL, SEARCHING, RETRY, CANDIDATES, READY }

    private final OnlineResultsView.ReadAction read;
    private final DiscoverRepository repository;
    private final DiscoverSearch search;
    private final ScrollView scroll;
    private final EditionChoicesView choices;
    private final ActionSheet sheet;
    private final ShelfCover cover;
    private final TextView metadata, intro, latest, status;
    private final LinearLayout searchState;
    private final ProgressBar loading;
    private final Button source;
    private RankBook book;
    private Bitmap bitmap;
    private Runnable detail, thumbnail;
    private Step step = Step.INITIAL;
    private boolean detailPending;

    DiscoverBookSheet(Context context, ReadingSettings appearance, DiscoverRepository repository,
                      RankBook book, OnlineResultsView.ReadAction read) {
        this.read = read;
        this.repository = repository;
        this.book = book;
        search = new DiscoverSearch(context);
        sheet = new ActionSheet(context, appearance, book.title);
        LinearLayout panel = Ui.column(context);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        cover = new ShelfCover(context);
        panel.addView(cover, Ui.dp(context, 92), Ui.dp(context, 128));
        Ui.gap(panel, 12);
        metadata = Ui.text(context, "", 14, appearance.panelInk(190));
        metadata.setGravity(Gravity.CENTER);
        panel.addView(metadata);
        Ui.gap(panel, 10);
        intro = Ui.text(context, "", 15, appearance.panelText());
        intro.setLineSpacing(Ui.dp(context, 3), 1);
        panel.addView(intro, Ui.MATCH, Ui.WRAP);
        Ui.gap(panel, 12);
        latest = Ui.text(context, "", 14, appearance.panelInk(184));
        panel.addView(latest, Ui.MATCH, Ui.WRAP);
        searchState = Ui.row(context);
        searchState.setVisibility(View.GONE);
        searchState.setGravity(Gravity.CENTER);
        Ui.pad(searchState, 0, 12);
        loading = new ProgressBar(context);
        loading.getIndeterminateDrawable().setTint(Ui.accent(appearance));
        searchState.addView(loading, Ui.dp(context, 20), Ui.dp(context, 20));
        status = Ui.text(context, "", 14, Ui.accent(appearance));
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.pad(status, 8, 0);
        status.setGravity(Gravity.CENTER);
        searchState.addView(status, Ui.WRAP, Ui.WRAP);
        panel.addView(searchState, Ui.MATCH, Ui.WRAP);
        choices = new EditionChoicesView(sheet, appearance, hit -> updateAction());
        panel.addView(choices, Ui.MATCH, Ui.WRAP);
        scroll = new ScrollView(context);
        scroll.setVerticalFadingEdgeEnabled(false);
        scroll.addView(panel, Ui.MATCH, Ui.WRAP);
        sheet.content(scroll);
        sheet.action(DialogInterface.BUTTON_NEGATIVE, "返回", null);
        sheet.action(DialogInterface.BUTTON_POSITIVE, "搜索书源", null);
        source = sheet.getButton(DialogInterface.BUTTON_POSITIVE);
        source.setOnClickListener(v -> act());
        sheet.setOnDismissListener(d -> release());
    }

    void show() {
        render();
        sheet.show();
        if (!book.cover.isEmpty()) loadCover();
        detailPending = true;
        detail = repository.observeDetail(book, true, result -> {
            if (!sheet.isShowing()) return;
            detailPending = false;
            if (result == null) {
                if (book.title.isEmpty()) message("作品信息暂未获取，请重新打开");
                search.detailFinished(book);
                return;
            }
            book = result;
            render();
            search.detailFinished(book);
            if (thumbnail == null && !book.cover.isEmpty()) loadCover();
        });
    }

    private void loadCover() {
        thumbnail = repository.observeCover(book, result -> {
            if (!sheet.isShowing()) return;
            bitmap = result;
            cover.bindRank(book, result);
        });
    }

    private void render() {
        sheet.setTitle(book.title.isEmpty() ? "正在获取书名…" : book.title);
        List<String> fields = new ArrayList<>();
        for (String value : new String[]{book.author, book.category, book.wordCount, book.status}) {
            if (!value.isEmpty()) fields.add(value);
        }
        metadata.setText(String.join(" · ", fields));
        intro.setText(book.intro);
        latest.setText(book.latestChapter.isEmpty() ? "" : "最新章节 · " + SourceDisplayName.message(book.latestChapter));
        cover.bindRank(book, bitmap);
        updateAction();
    }

    private void updateAction() {
        switch (step) {
            case INITIAL:
            case RETRY:
                source.setText(step == Step.INITIAL ? "搜索书源" : "重新搜索");
                source.setEnabled(!book.title.trim().isEmpty());
                break;
            case SEARCHING:
                source.setText("搜索中");
                source.setEnabled(false);
                break;
            case CANDIDATES:
                source.setText("确认选择");
                source.setEnabled(choices.selected() != null);
                break;
            case READY:
                source.setText(choices.readLabel());
                source.setEnabled(true);
                break;
        }
    }

    private void act() {
        if (!sheet.isShowing() || !source.isEnabled()) return;
        if (step == Step.READY) {
            close();
            choices.read(read);
        } else if (step == Step.CANDIDATES) {
            step = Step.READY;
            message("已确认同名作品");
            choices.confirmSelection();
        } else {
            step = Step.SEARCHING;
            message("正在搜索…");
            updateAction();
            search.search(book, detailPending, this::showExact, this::showCandidates, this::showError);
        }
    }

    private void showExact(List<NovelSearch.Hit> hits) {
        if (!sheet.isShowing()) return;
        boolean first = step == Step.SEARCHING;
        if (first) {
            step = Step.READY;
            message("选择书源");
        }
        choices.add(hits);
        if (first) revealStatus();
    }

    private void showCandidates(List<NovelSearch.Hit> hits) {
        if (!sheet.isShowing() || step != Step.SEARCHING) return;
        step = Step.CANDIDATES;
        message("未找到同作者作品，请选择同名作品");
        choices.showCandidates(hits);
        updateAction();
        revealStatus();
    }

    private void showError(String message) {
        if (!sheet.isShowing() || step != Step.SEARCHING) return;
        step = Step.RETRY;
        message(message);
        updateAction();
        revealStatus();
    }

    private void message(String text) {
        searchState.setVisibility(View.VISIBLE);
        loading.setVisibility(step == Step.SEARCHING ? View.VISIBLE : View.GONE);
        status.setText(text);
    }

    private void revealStatus() {
        scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (sheet.isShowing()) scroll.scrollTo(0, searchState.getTop());
                return true;
            }
        });
    }

    private void release() {
        search.cancel();
        choices.release();
        if (detail != null) detail.run();
        if (thumbnail != null) thumbnail.run();
        detail = thumbnail = null;
    }

    void close() {
        release();
        sheet.dismiss();
    }
}
