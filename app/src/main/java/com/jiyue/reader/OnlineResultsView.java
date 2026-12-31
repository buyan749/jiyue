package com.jiyue.reader;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class OnlineResultsView extends LinearLayout {
    interface ReadAction { void read(NovelSearch.Hit hit, List<NovelSearch.Hit> editions); }
    private static final int PREFETCH_BOOKS = 100;
    private final ReadingSettings appearance;
    private final EditionPicker picker;
    private SourceDisplayName names;
    private String sourceIds = "";
    private final TextView summary;
    private final TextView empty;
    private final ListView results;
    private final List<List<NovelSearch.Hit>> books = new ArrayList<>();
    private final ResultAdapter adapter = new ResultAdapter();
    private List<NovelSearch.SourceState> sourceStates = Collections.emptyList();
    private boolean statesExpanded;
    private int succeeded;
    private final ResultIntroLoader intros = ResultIntroLoader.SHARED;
    private final LatestChapters latest = LatestChapters.SHARED;
    private final Set<NovelSearch.Hit> prefetchOrder = new LinkedHashSet<>();
    private final Set<NovelSearch.Hit> prefetching = new HashSet<>();
    private final Runnable introFetched = this::updatePrefetch;
    private boolean listVisible;
    private String query = "";
    private Pattern keyword;

    OnlineResultsView(Context c, ReadingSettings appearance, ReadAction read) {
        super(c);
        this.appearance = appearance;
        picker = new EditionPicker(c, appearance, read);
        setOrientation(VERTICAL);
        summary = Ui.text(c, "", 13, appearance.panelInk(166));
        Ui.pad(summary, 18, 8);
        summary.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(summary, Ui.MATCH, Ui.WRAP);
        results = new ListView(c);
        results.setDivider(null);
        results.setAdapter(adapter);
        results.setOnItemClickListener((parent, view, position, id) -> {
            if (position < books.size()) {
                picker.show(books.get(position));
            } else if (position == books.size() && !sourceStates.isEmpty()) {
                statesExpanded = !statesExpanded;
                adapter.notifyDataSetChanged();
            }
        });
        addView(results, new LayoutParams(Ui.MATCH, 0, 1));
        empty = Ui.text(c, "", 15, appearance.panelInk(178));
        empty.setGravity(Gravity.CENTER);
        empty.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.pad(empty, 24, 12);
        addView(empty, new LayoutParams(Ui.MATCH, 0, 1));
        clear();
    }

    void clear() {
        statesExpanded = false;
        display("", null, "输入书名或作者后，点「搜索」");
    }

    void beginSearch() {
        statesExpanded = false;
        display("", null, "正在查询书源…");
        results.setSelection(0);
    }

    void display(String term, NovelSearch.Report report, String status) {
        if (!query.equals(term)) {
            query = term;
            keyword = term.isEmpty() ? null : Pattern.compile(Pattern.quote(term),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }
        sourceStates = report == null ? Collections.emptyList() : report.sourceStates;
        succeeded = 0;
        StringBuilder ids = new StringBuilder();
        for (NovelSearch.SourceState source : sourceStates) {
            ids.append(source.source.id).append('\n');
            if (source.status == NovelSearch.SourceStatus.SUCCEEDED) succeeded++;
        }
        Map<String, List<NovelSearch.Hit>> grouped = new LinkedHashMap<>();
        List<NovelSearch.Hit> hits = report == null ? Collections.emptyList() : report.hits;
        for (NovelSearch.Hit hit : hits) {
            if (sourceStates.isEmpty()) ids.append(hit.source.id).append('\n');
            String author = hit.author.isEmpty() ? hit.url : hit.author;
            String key = hit.title.trim().toLowerCase(Locale.ROOT) + "\n" + author.trim().toLowerCase(Locale.ROOT);
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(hit);
        }
        if (names == null || !sourceIds.contentEquals(ids)) {
            names = ids.length() == 0 ? new SourceDisplayName(Collections.emptyList())
                    : SourceDisplayName.forResults(getContext(), hits, sourceStates);
            sourceIds = ids.toString();
        }
        books.clear();
        books.addAll(grouped.values());
        boolean showList = !sourceStates.isEmpty() || !books.isEmpty();
        TextView statusView = showList ? summary : empty;
        if (!TextUtils.equals(statusView.getText(), status)) statusView.setText(status);
        summary.setVisibility(showList ? VISIBLE : GONE);
        empty.setVisibility(showList ? GONE : VISIBLE);
        results.setVisibility(showList ? VISIBLE : GONE);
        adapter.notifyDataSetChanged();
        updatePrefetch();
    }

    private void updatePrefetch() {
        Set<NovelSearch.Hit> wanted = new LinkedHashSet<>();
        if (listVisible) {
            for (int i = 0; i < Math.min(PREFETCH_BOOKS, books.size()); i++) {
                NovelSearch.Hit hit = intros.selectEdition(books.get(i));
                if (hit != null && intros.known(hit) == null) wanted.add(hit);
            }
        }
        prefetching.removeIf(hit -> {
            if (wanted.contains(hit)) return false;
            intros.unsubscribe(hit, introFetched);
            return true;
        });
        // Preserve outstanding books' turns. An alternate edition joins the back of the queue.
        prefetchOrder.retainAll(wanted);
        prefetchOrder.addAll(wanted);
        for (NovelSearch.Hit hit : prefetchOrder) {
            if (prefetching.size() >= ResultIntroLoader.CONCURRENCY) break;
            if (prefetching.add(hit)) intros.subscribe(hit, introFetched);
        }
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        listVisible = visible;
        updatePrefetch();
    }

    private final class ResultAdapter extends BaseAdapter {
        private static final int BOOK = 0, SOURCE_TOGGLE = 1, SOURCE = 2;
        @Override public int getCount() {
            if (sourceStates.isEmpty()) return books.size();
            return books.size() + 1 + (statesExpanded ? sourceStates.size() : 0);
        }
        @Override public int getViewTypeCount() { return 3; }
        @Override public int getItemViewType(int pos) {
            if (pos < books.size()) return BOOK;
            return pos == books.size() ? SOURCE_TOGGLE : SOURCE;
        }
        @Override public Object getItem(int pos) {
            switch (getItemViewType(pos)) {
                case BOOK: return books.get(pos);
                case SOURCE_TOGGLE: return succeeded + " / " + sourceStates.size() + " 个书源成功  " + (statesExpanded ? "▴" : "▾");
                default: return sourceDescription(sourceStates.get(pos - books.size() - 1));
            }
        }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return getItemViewType(position) != SOURCE; }
        @Override public long getItemId(int pos) { return pos; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            int type = getItemViewType(position);
            if (type == BOOK) {
                ResultRow row = recycled == null ? new ResultRow() : (ResultRow) recycled;
                row.bind(books.get(position));
                return row;
            }
            boolean toggle = type == SOURCE_TOGGLE;
            TextView row = (TextView) recycled;
            if (row == null) {
                row = Ui.text(getContext(), "", toggle ? 15 : 14, toggle ? Ui.accent(appearance) : appearance.panelInk(180));
                row.setLayoutParams(new AbsListView.LayoutParams(Ui.MATCH, Ui.WRAP));
                row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                row.setMinHeight(Ui.dp(getContext(), 48));
                Ui.pad(row, 18, 10);
            }
            row.setText((String) getItem(position));
            if (toggle) row.setContentDescription(sourceStates.size() + " 个书源中 " + succeeded
                    + " 个成功，" + (statesExpanded ? "收起书源状态" : "展开书源状态"));
            return row;
        }
    }

    private String sourceDescription(NovelSearch.SourceState state) {
        String label = names.get(state.source) + " · ";
        switch (state.status) {
            case QUEUED: return label + "等待中";
            case RUNNING: return label + "查询中";
            case SUCCEEDED: return label + "成功（" + state.hitCount + " 条结果）";
            case FAILED: return label + "失败\n" + SourceDisplayName.message(state.failure);
            default: throw new AssertionError(state.status);
        }
    }

    private CharSequence highlight(String value) {
        if (keyword == null || value.isEmpty()) return value;
        Matcher match = keyword.matcher(value);
        if (!match.find()) return value;
        SpannableString styled = new SpannableString(value);
        int color = appearance.dark() ? 0xFFFF8B91 : 0xFFC32D38;
        do {
            styled.setSpan(new ForegroundColorSpan(color), match.start(), match.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } while (match.find());
        return styled;
    }

    private final class ResultRow extends LinearLayout {
        final ShelfCover cover;
        final TextView title, byline, intro, chapter;
        private List<NovelSearch.Hit> editions = Collections.emptyList();
        private NovelSearch.Hit waiting;
        private NovelSearch.Hit waitingChapter;
        private final Runnable introReady = this::showIntro;
        private final Runnable chapterReady = this::showChapter;
        private String shownIntro, shownQuery;

        ResultRow() {
            super(OnlineResultsView.this.getContext());
            Context c = getContext();
            setOrientation(VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(Ui.MATCH, Ui.WRAP));
            Ui.pad(this, 16, 0);

            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.TOP);
            Ui.pad(row, 0, 8);
            addView(row, Ui.MATCH, Ui.WRAP);
            cover = new ShelfCover(c);
            row.addView(cover, Ui.dp(c, 66), Ui.dp(c, 88));
            Ui.gap(row, 10);

            LinearLayout info = Ui.column(c);
            info.setMinimumHeight(Ui.dp(c, 88));
            row.addView(info, Ui.weight());
            title = line(info, 16, appearance.panelText(), 1);
            Ui.bold(title);
            byline = line(info, 13, appearance.panelInk(182), 1);
            byline.setPaddingRelative(0, Ui.dp(c, 4), 0, 0);
            info.addView(new View(c), new LayoutParams(1, 0, 1));
            intro = line(info, 13, appearance.panelInk(166), 2);
            intro.setPaddingRelative(0, Ui.dp(c, 3), 0, 0);
            chapter = line(info, 13, appearance.panelInk(182), 1);
            chapter.setPaddingRelative(0, Ui.dp(c, 4), 0, 0);
            View divider = new View(c);
            divider.setBackgroundColor(appearance.panelInk(25));
            addView(divider, Ui.MATCH, 1);
        }

        private TextView line(LinearLayout parent, int sp, int color, int lines) {
            TextView line = Ui.text(getContext(), "", sp, color);
            line.setMaxLines(lines);
            line.setEllipsize(TextUtils.TruncateAt.END);
            line.setIncludeFontPadding(false);
            parent.addView(line, Ui.MATCH, Ui.WRAP);
            return line;
        }

        void bind(List<NovelSearch.Hit> editions) {
            this.editions = editions;
            NovelSearch.Hit hit = editions.get(0);
            NovelSearch.Hit jacket = hit;
            String category = "", status = "", wordCount = "";
            for (NovelSearch.Hit edition : editions) {
                if (category.isEmpty()) category = edition.category;
                if (status.isEmpty()) status = edition.status;
                if (wordCount.isEmpty()) wordCount = edition.wordCount;
                if (jacket.coverUrl.isEmpty() && !edition.coverUrl.isEmpty()) jacket = edition;
            }
            cover.bindSearchResult(hit.title, jacket);
            title.setText(highlight(hit.title));
            List<String> metadata = new ArrayList<>(4);
            if (!hit.author.isEmpty()) metadata.add(hit.author);
            if (!category.isEmpty()) metadata.add(category);
            if (!status.isEmpty()) metadata.add(status);
            if (!wordCount.isEmpty()) metadata.add(wordCount);
            byline.setText(highlight(TextUtils.join(" · ", metadata)));
            byline.setVisibility(metadata.isEmpty() ? GONE : VISIBLE);
            showIntro();
            showChapter();
        }

        private boolean visible() {
            return isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE && !isTemporarilyDetached();
        }

        private void showChapter() {
            NovelSearch.Hit shown = editions.get(0);
            for (NovelSearch.Hit hit : editions) {
                if (!TextUtils.isEmpty(latest.known(hit))) {
                    shown = hit;
                    break;
                }
                if ("".equals(latest.known(shown)) && latest.known(hit) == null) shown = hit;
            }
            String text = names.get(shown.source) + " · " + latest.detail(shown);
            if (!TextUtils.equals(chapter.getText(), text)) chapter.setText(text);
            waitForChapter(visible() && latest.known(shown) == null ? shown : null);
        }

        private void waitForChapter(NovelSearch.Hit next) {
            if (next == waitingChapter) return;
            if (waitingChapter != null) latest.unsubscribe(waitingChapter, chapterReady);
            waitingChapter = next;
            if (next != null) latest.subscribe(next, chapterReady);
        }

        private void showIntro() {
            NovelSearch.Hit edition = intros.selectEdition(editions);
            String known = edition == null ? "" : intros.known(edition);
            String description = known == null ? "" : known;
            if (!description.equals(shownIntro) || !query.equals(shownQuery)) {
                shownIntro = description;
                shownQuery = query;
                intro.setText(highlight(description));
                intro.setVisibility(description.isEmpty() ? GONE : VISIBLE);
            }
            waitFor(known == null && visible() ? edition : null);
        }

        private void waitFor(NovelSearch.Hit next) {
            if (next == waiting) return;
            if (waiting != null) intros.unsubscribe(waiting, introReady);
            waiting = next;
            if (next != null) intros.subscribe(next, introReady);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            showIntro();
            showChapter();
        }

        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            if (visible) {
                showIntro();
                showChapter();
            } else {
                waitFor(null);
                waitForChapter(null);
            }
        }

        @Override public void onFinishTemporaryDetach() {
            super.onFinishTemporaryDetach();
            showIntro();
            showChapter();
        }

        @Override public void onStartTemporaryDetach() {
            super.onStartTemporaryDetach();
            waitFor(null);
            waitForChapter(null);
        }

        @Override protected void onDetachedFromWindow() {
            waitFor(null);
            waitForChapter(null);
            super.onDetachedFromWindow();
        }
    }

    @Override protected void onDetachedFromWindow() {
        listVisible = false;
        updatePrefetch();
        picker.close();
        super.onDetachedFromWindow();
    }
}
