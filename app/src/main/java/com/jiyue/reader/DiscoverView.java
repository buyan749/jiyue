package com.jiyue.reader;

import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DiscoverView extends LinearLayout {
    static final class Position {
        RankQuery query;
        String anchor;
        int first, offset, visible;
    }

    private static final int BATCH = 20;
    private final ReadingSettings appearance;
    private final DiscoverRepository repository;
    private final SharedPreferences prefs;
    private final Position position;
    private final OnlineResultsView.ReadAction read;
    private final DiscoverOptionsOverlay overlay;
    private final ScrollView options;
    private final LinearLayout groups, filters;
    private final ListView list;
    private final TextView status, pull;
    private final BookAdapter adapter = new BookAdapter();
    private final List<RankProvider> providers;
    private DiscoverRepository.State state;
    private Runnable unsubscribe;
    private ActionSheet dialog;
    private DiscoverBookSheet bookSheet;
    private int visible;
    private boolean restoring;
    private boolean scrolling;
    private float startX, startY;
    private boolean pulling;
    private boolean closing;

    DiscoverView(Context context, ReadingSettings appearance, Position position,
                 Runnable shelf, OnlineResultsView.ReadAction read, DiscoverOptionsOverlay overlay) {
        super(context);
        this.appearance = appearance;
        this.position = position;
        this.read = read;
        this.overlay = overlay;
        repository = DiscoverRepository.get(context);
        providers = repository.providers();
        prefs = context.getSharedPreferences("discover", Context.MODE_PRIVATE);
        setOrientation(VERTICAL);
        setBackgroundColor(appearance.shelfBackground());
        LinearLayout header = Ui.row(context);
        header.setPadding(dp(8), 0, dp(8), 0);
        header.addView(tab("书架", false, shelf));
        header.addView(tab("发现", true, null));
        header.addView(new View(context), new LayoutParams(0, 1, 1));
        header.addView(tab("来源管理", false, this::manage));
        addView(header, Ui.MATCH, Ui.WRAP);
        options = new ScrollView(context) {
            @Override protected void onMeasure(int width, int height) {
                int available = MeasureSpec.getSize(height);
                int reserved = dp(104) + dp(34);
                int limit = Math.max(available / 3, available - reserved);
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        options.setVerticalFadingEdgeEnabled(false);
        groups = Ui.column(context);
        options.addView(groups, Ui.MATCH, Ui.WRAP);
        addView(options, Ui.MATCH, Ui.WRAP);
        filters = Ui.column(context);
        pull = Ui.text(context, "", 13, appearance.panelInk(172));
        pull.setGravity(Gravity.CENTER);
        pull.setVisibility(GONE);
        addView(pull, Ui.MATCH, dp(34));
        list = new ListView(context) {
            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                if (!restoring || visible == 0 || getChildCount() == 0) return;
                restoring = false;
                int target = Math.min(position.first, visible - 1);
                for (int i = 0; i < visible; i++) {
                    if (state.books.get(i).key().equals(position.anchor)) {
                        target = i;
                        break;
                    }
                }
                // 首轮布局先建立行和可视区，再将锚点应用到同一帧的子项布局。
                setSelectionFromTop(target, position.offset - getListPaddingTop());
                layoutChildren();
            }
        };
        list.setDivider(null);
        status = Ui.text(context, "", 14, appearance.panelInk(178));
        status.setGravity(Gravity.CENTER);
        status.setMinHeight(dp(56));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        list.addFooterView(status, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, item, index, id) -> {
            if (index < visible) {
                saveForReading();
                if (bookSheet != null) bookSheet.close();
                RankBook book = adapter.getItem(index);
                if (item instanceof BookRow && book.key().equals(((BookRow) item).book.key())) {
                    book = ((BookRow) item).book;
                }
                bookSheet = new DiscoverBookSheet(getContext(), appearance, repository, book, read);
                bookSheet.show();
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int mode) {
                scrolling = mode != SCROLL_STATE_IDLE;
                if (scrolling) restoring = false;
            }

            @Override public void onScroll(AbsListView view, int first, int count, int total) {
                if (scrolling && first + count >= visible && count > 0) more(false);
            }
        });
        addView(list, new LayoutParams(Ui.MATCH, 0, 1));
    }

    private int dp(int value) { return Ui.dp(getContext(), value); }

    private TextView tab(String label, boolean selected, Runnable action) {
        return DiscoverOptionGroup.tab(getContext(), appearance, label, selected, action);
    }

    private boolean enabled(RankProvider provider) {
        return prefs.getBoolean("enabled." + provider.id(), true);
    }

    void open() {
        if (unsubscribe != null) return;
        String wanted = position.query == null ? prefs.getString("last", "") : position.query.providerId;
        RankProvider selected = null;
        for (RankProvider provider : providers) {
            if (!enabled(provider)) continue;
            if (selected == null || provider.id().equals(wanted)) selected = provider;
        }
        if (selected == null) {
            position.query = null;
            repository.pin(null);
            state = null;
            visible = 0;
            adapter.notifyDataSetChanged();
            groups.removeAllViews();
            filters.removeAllViews();
            status.setText("暂无启用的发现来源");
            status.setOnClickListener(v -> manage());
            return;
        }
        if (position.query == null || !selected.id().equals(position.query.providerId)) {
            selectSite(selected);
        } else {
            subscribe(selected, true);
        }
    }

    private void selectSite(RankProvider provider) {
        options.scrollTo(0, 0);
        prefs.edit().putString("last", provider.id()).apply();
        select(provider, provider.catalog().get(0).id, Collections.emptyMap());
    }

    private void select(RankProvider provider, String board, Map<String, String> values) {
        if (unsubscribe != null) unsubscribe.run();
        position.query = new RankQuery(provider.id(), board, values);
        position.anchor = null;
        position.first = position.offset = position.visible = 0;
        subscribe(provider, false);
    }

    private void subscribe(RankProvider selected, boolean restore) {
        state = null;
        visible = 0;
        restoring = restore && position.anchor != null;
        groups.removeAllViews();
        List<RankProvider> enabled = new ArrayList<>();
        List<String> sites = new ArrayList<>();
        for (RankProvider provider : providers) {
            if (!enabled(provider)) continue;
            enabled.add(provider);
            sites.add(provider.name());
        }
        groups.addView(new DiscoverOptionGroup(overlay, "网站", sites, enabled.indexOf(selected),
                index -> selectSite(enabled.get(index))), Ui.MATCH, Ui.WRAP);
        List<RankBoard> catalog = selected.catalog();
        List<String> boards = new ArrayList<>();
        int active = -1;
        for (RankBoard board : catalog) {
            if (board.id.equals(position.query.boardId)) active = boards.size();
            boards.add(board.name);
        }
        groups.addView(new DiscoverOptionGroup(overlay, "榜单", boards, active,
                index -> select(selected, catalog.get(index).id, Collections.emptyMap())), Ui.MATCH, Ui.WRAP);
        groups.addView(filters, Ui.MATCH, Ui.WRAP);
        repository.pin(position.query);
        unsubscribe = repository.observe(position.query, value -> display(selected, value));
    }

    private void display(RankProvider provider, DiscoverRepository.State value) {
        boolean changed = state == null || value.books != state.books;
        if (state == null || value.filters != state.filters) showFilters(provider, value.filters);
        state = value;
        if (changed) {
            int wanted = restoring ? position.visible : value.paging ? visible + BATCH : visible;
            visible = Math.min(value.books.size(), Math.max(BATCH, wanted));
            adapter.notifyDataSetChanged();
            if (position.anchor == null && !value.paging) {
                list.setSelection(0);
            }
        }
        footer();
    }

    private void showFilters(RankProvider provider, List<RankFilter> values) {
        if (state == null) filters.removeAllViews();
        for (int i = 0; i < values.size(); i++) {
            RankFilter filter = values.get(i);
            if (state != null && i < state.filters.size()) {
                RankFilter old = state.filters.get(i);
                if (old.id.equals(filter.id) && old.name.equals(filter.name)
                        && new ArrayList<>(old.options.entrySet()).equals(new ArrayList<>(filter.options.entrySet()))) {
                    continue;
                }
                overlay.dismissIfAnchoredTo(filters.getChildAt(i));
                filters.removeViewAt(i);
            }
            Map<String, String> choices = new LinkedHashMap<>(filter.options);
            String fallback = choices.isEmpty() ? "" : choices.keySet().iterator().next();
            String chosen = position.query.filters.getOrDefault(filter.id, fallback);
            choices.putIfAbsent(chosen, chosen);
            List<String> keys = new ArrayList<>(choices.keySet());
            filters.addView(new DiscoverOptionGroup(overlay, filter.name, new ArrayList<>(choices.values()),
                    keys.indexOf(chosen), index -> {
                        Map<String, String> next = new LinkedHashMap<>(position.query.filters);
                        next.put(filter.id, keys.get(index));
                        select(provider, position.query.boardId, next);
                    }), i, new LayoutParams(Ui.MATCH, Ui.WRAP));
        }
        while (filters.getChildCount() > values.size()) {
            overlay.dismissIfAnchoredTo(filters.getChildAt(values.size()));
            filters.removeViewAt(values.size());
        }
    }

    private void footer() {
        status.setOnClickListener(null);
        if (state.loading) {
            status.setText(state.paging ? "正在加载更多…" : "正在刷新…");
        } else if (visible < state.books.size()) {
            status.setText(state.error.isEmpty() ? "加载更多" : "刷新失败 · 查看缓存中的更多作品");
            status.setOnClickListener(v -> more(true));
        } else if (!state.error.isEmpty()) {
            status.setText(state.error);
            status.setOnClickListener(v -> {
                if (state.paging) more(true);
                else repository.refresh(position.query);
            });
        } else if (state.empty) {
            status.setText("暂无上榜作品");
        } else if (state.hasMore) {
            status.setText("加载更多");
            status.setOnClickListener(v -> more(true));
        } else {
            status.setText("已显示全部");
        }
    }

    private void more(boolean manual) {
        if (state == null || state.loading) return;
        if (visible < state.books.size()) {
            visible = Math.min(state.books.size(), visible + BATCH);
            adapter.notifyDataSetChanged();
            footer();
        } else if (state.hasMore && (manual || state.error.isEmpty())) {
            repository.more(position.query);
        }
    }

    private void manage() {
        String[] names = new String[providers.size()];
        boolean[] choices = new boolean[names.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = providers.get(i).name();
            choices[i] = enabled(providers.get(i));
        }
        dialog = new ActionSheet(getContext(), appearance, "发现来源管理");
        dialog.multiChoices(names, choices, (index, active) -> {
            String id = providers.get(index).id();
            prefs.edit().putBoolean("enabled." + id, active).apply();
            if (!active) repository.cancel(id);
        });
        dialog.action(DialogInterface.BUTTON_POSITIVE, "完成", null);
        dialog.setOnDismissListener(d -> {
            if (closing || getVisibility() != VISIBLE || !isAttachedToWindow()) return;
            close();
            open();
        });
        dialog.show();
    }

    boolean canChangePage(float y) { return y >= list.getTop() && !pulling; }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            startX = event.getX();
            startY = event.getY();
            pulling = false;
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && startY >= list.getTop()
                && state != null && !list.canScrollVertically(-1)) {
            float dy = event.getY() - startY;
            if (dy > ViewConfiguration.get(getContext()).getScaledTouchSlop()
                    && dy > Math.abs(event.getX() - startX) * 1.5f) {
                pulling = true;
                return true;
            }
        }
        return super.onInterceptTouchEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!pulling) return super.onTouchEvent(event);
        boolean ready = event.getY() - startY >= dp(60);
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            pulling = false;
            pull.setVisibility(GONE);
            if (ready && event.getActionMasked() == MotionEvent.ACTION_UP) repository.refresh(position.query);
        } else {
            pull.setVisibility(VISIBLE);
            pull.setText(ready ? "松开刷新" : "下拉刷新");
        }
        return true;
    }

    void savePosition() {
        if (restoring || state == null || visible == 0 || list.getChildCount() == 0) return;
        position.first = Math.min(list.getFirstVisiblePosition(), visible - 1);
        position.offset = list.getChildAt(0).getTop();
        position.anchor = state.books.get(position.first).key();
        position.visible = visible;
    }

    void saveForReading() {
        savePosition();
        if (position.query != null) repository.retainForReading(position.query);
    }

    void close() {
        overlay.clear();
        savePosition();
        restoring = false;
        if (unsubscribe != null) unsubscribe.run();
        unsubscribe = null;
        if (bookSheet != null) bookSheet.close();
        bookSheet = null;
        if (dialog != null) {
            closing = true;
            dialog.dismiss();
            dialog = null;
            closing = false;
        }
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child instanceof BookRow) ((BookRow) child).cancel();
        }
    }

    @Override protected void onDetachedFromWindow() {
        close();
        super.onDetachedFromWindow();
    }

    private final class BookAdapter extends BaseAdapter {
        @Override public int getCount() { return visible; }
        @Override public RankBook getItem(int index) { return state.books.get(index); }
        @Override public long getItemId(int index) { return index; }

        @Override public View getView(int index, View recycled, ViewGroup parent) {
            BookRow row = recycled == null ? new BookRow() : (BookRow) recycled;
            row.bind(getItem(index));
            return row;
        }
    }

    private final class BookRow extends LinearLayout {
        private final TextView rank, title, author, intro;
        private final ShelfCover cover;
        private RankBook book;
        private Runnable detail, thumbnail;
        private Bitmap bitmap;

        BookRow() {
            super(DiscoverView.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            Ui.pad(this, 12, 10);
            rank = Ui.text(getContext(), "", 15, Ui.accent(appearance));
            rank.setGravity(Gravity.CENTER);
            addView(rank, dp(42), Ui.WRAP);
            cover = new ShelfCover(getContext());
            addView(cover, dp(60), dp(84));
            Ui.gap(this, 12);
            LinearLayout column = Ui.column(getContext());
            title = Ui.text(getContext(), "", 16, appearance.panelText());
            Ui.bold(title);
            author = Ui.text(getContext(), "", 13, appearance.panelInk(170));
            intro = Ui.text(getContext(), "", 13, appearance.panelInk(186));
            for (TextView label : new TextView[]{title, author, intro}) {
                label.setMaxLines(label == intro ? 2 : 1);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                column.addView(label, Ui.MATCH, Ui.WRAP);
            }
            addView(column, Ui.weight());
        }

        void bind(RankBook book) {
            cancel();
            this.book = book;
            bitmap = null;
            render();
            if (isAttachedToWindow()) load();
        }

        void render() {
            rank.setText(String.valueOf(book.rank));
            title.setText(book.title.isEmpty() ? "正在获取书名…" : book.title);
            author.setText(book.author + (book.category.isEmpty() ? "" : " · " + book.category));
            intro.setText(book.intro);
            cover.bindRank(book, bitmap);
        }

        void load() {
            if (book == null || detail != null || thumbnail != null) return;
            if (!book.cover.isEmpty()) loadCover();
            if (book.title.isEmpty() || book.author.isEmpty() || book.intro.isEmpty() || book.cover.isEmpty()) {
                detail = repository.observeDetail(book, false, result -> {
                    if (result == null) {
                        if (book.title.isEmpty()) title.setText("书名暂未获取");
                        return;
                    }
                    book = result;
                    render();
                    if (thumbnail == null && !book.cover.isEmpty()) loadCover();
                });
            }
        }

        private void loadCover() {
            thumbnail = repository.observeCover(book, result -> {
                bitmap = result;
                cover.bindRank(book, result);
            });
        }

        void cancel() {
            if (detail != null) detail.run();
            if (thumbnail != null) thumbnail.run();
            detail = thumbnail = null;
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            load();
        }

        @Override protected void onDetachedFromWindow() {
            cancel();
            super.onDetachedFromWindow();
        }
    }
}
