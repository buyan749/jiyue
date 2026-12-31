package com.jiyue.reader;

import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DiscoverUiTest {
    private final AtomicInteger requests = new AtomicInteger();
    private final List<NovelSearch.Hit> opened = new ArrayList<>();
    private ActivityController<MainActivity> controller;
    private MainActivity activity;
    private ReadingSettings appearance;
    private DiscoverRepository repository;
    private DiscoverBookSheet details;
    private ActionSheet sheet;
    private Button action;
    private EditionChoicesView choices;

    @Before public void setup() {
        controller = Robolectric.buildActivity(MainActivity.class);
        activity = controller.get();
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < 24; i++) options.put(String.valueOf(i), "历史分类" + i);
        RankFilter category = new RankFilter("category", "分类", options);
        RankProvider provider = new RankProvider() {
            @Override public String id() { return "fixture"; }
            @Override public String name() { return "测试网站"; }
            @Override public List<RankBoard> catalog() {
                return Collections.singletonList(new RankBoard("rank", "作品榜", category));
            }
            @Override public RankPage loadPage(RankQuery query, String cursor) {
                requests.incrementAndGet();
                return new RankPage(Collections.singletonList(book()), null, Collections.singletonList(category));
            }
            @Override public RankBook loadDetail(RankBook book) { return book; }
            @Override public byte[] loadCover(RankBook book) { return new byte[0]; }
        };
        repository = new DiscoverRepository(new DiscoverCache(activity.getCacheDir()),
                Collections.singletonList(provider));
        ReflectionHelpers.setStaticField(DiscoverRepository.class, "instance", repository);
        controller.setup();
        appearance = new ReadingSettings(activity);
    }

    @After public void teardown() {
        if (details != null) details.close();
        controller.pause().stop().destroy();
        ReflectionHelpers.setStaticField(DiscoverRepository.class, "instance", null);
    }

    private RankBook book() {
        String intro = String.join("", Collections.nCopies(80, "榜单原简介。"));
        return new RankBook("fixture", "1", "https://example.org/1", 1, "作品", "作者",
                "", "分类", "", "", intro, "第九章", "", "");
    }

    private static void layout(View view, int width, int height) {
        int mode = view instanceof HomeView ? View.MeasureSpec.EXACTLY : View.MeasureSpec.AT_MOST;
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, mode));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private static View arrow(DiscoverOptionGroup group) {
        return group.getChildAt(group.getChildCount() - 1);
    }

    @Test public void measuredRowsReserveArrowOnlyForOverflowAndPromoteSelected() {
        DiscoverOptionsOverlay overlay = new DiscoverOptionsOverlay(activity, appearance);
        List<String> labels = Collections.nCopies(8, "分类");
        DiscoverOptionGroup group = new DiscoverOptionGroup(overlay, "分类", labels, 7, index -> {});
        layout(group, 1024, 480);
        int item = group.getChildAt(0).getMeasuredWidth();
        int selected = group.getChildAt(7).getMeasuredWidth();
        int padding = group.getPaddingLeft() + group.getPaddingRight();
        int row = group.getChildAt(0).getHeight();
        assertEquals(row, group.getHeight());
        assertEquals(View.INVISIBLE, arrow(group).getVisibility());
        layout(group, padding + 4 * item + Math.max(0, selected - item), 480);
        assertEquals(2 * row, group.getHeight());
        assertEquals(View.INVISIBLE, arrow(group).getVisibility());
        layout(group, padding + 3 * item, 480);
        assertEquals(View.VISIBLE, arrow(group).getVisibility());
        assertEquals(row, arrow(group).getTop());
        assertEquals(row, group.getChildAt(7).getTop());
        assertTrue(group.getChildAt(7).getRight() <= arrow(group).getLeft());
        assertEquals(View.INVISIBLE, group.getChildAt(6).getVisibility());
        DiscoverOptionGroup expanded = group.expandedCopy();
        layout(expanded, group.getWidth(), 480);
        assertTrue(expanded.getHeight() > 2 * row);
        assertTrue(expanded.getChildAt(7).getTop() > expanded.getChildAt(3).getTop());
        assertEquals(-90, arrow(expanded).getRotation(), 0);
    }

    private static void gesture(HomeView home, int x, int y, int endX) {
        long start = SystemClock.uptimeMillis();
        long time = start;
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(start, time, action,
                    action == MotionEvent.ACTION_DOWN ? x : endX, y, 0);
            home.dispatchTouchEvent(event);
            event.recycle();
            time += 10;
        }
    }

    private static void finishAnimation() {
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS);
    }

    private HomeView compactHome(int width, int height) {
        HomeView home = ReflectionHelpers.getField(activity, "home");
        ViewGroup.LayoutParams params = home.getLayoutParams();
        params.width = width;
        params.height = height;
        home.setLayoutParams(params);
        ReflectionHelpers.callInstanceMethod(home, "show", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        finishAnimation();
        layout(home, width, height);
        return home;
    }

    @Test public void smallScreenOverlayDoesNotMoveListOrPassThroughTouches() {
        HomeView home = compactHome(240, 260);
        DiscoverView discover = ReflectionHelpers.getField(home, "discover");
        DiscoverOptionsOverlay overlay = ReflectionHelpers.getField(home, "overlay");
        ListView list = ReflectionHelpers.getField(discover, "list");
        ScrollView options = ReflectionHelpers.getField(discover, "options");
        LinearLayout filters = ReflectionHelpers.getField(discover, "filters");
        DiscoverOptionGroup group = (DiscoverOptionGroup) filters.getChildAt(0);
        assertTrue(options.canScrollVertically(1));
        assertTrue(list.getHeight() >= Ui.dp(activity, 104));
        options.scrollTo(0, 1000);
        int top = list.getTop();
        int height = list.getHeight();
        arrow(group).performClick();
        layout(home, 240, 260);
        finishAnimation();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        ScrollView panel = (ScrollView) overlay.getChildAt(0);
        assertTrue(panel.getTop() >= options.getTop());
        assertTrue(panel.getBottom() <= home.getHeight());
        assertTrue(panel.canScrollVertically(1));
        assertEquals(top, list.getTop());
        assertEquals(height, list.getHeight());
        AtomicInteger touches = new AtomicInteger();
        list.setOnTouchListener((view, event) -> {
            touches.incrementAndGet();
            return true;
        });
        gesture(home, 20, top + 10, 200);
        assertEquals(0, touches.get());
        assertTrue(home.handleBack());
        finishAnimation();
        assertEquals(View.GONE, overlay.getVisibility());
        assertEquals(View.VISIBLE, discover.getVisibility());
        arrow(group).performClick();
        layout(home, 240, 260);
        finishAnimation();
        gesture(home, 20, 20, 20);
        finishAnimation();
        assertEquals(View.GONE, overlay.getVisibility());
        assertEquals(View.VISIBLE, discover.getVisibility());
        assertTrue(requests.get() <= 1);
    }

    private static int[] center(HomeView home, View child) {
        Rect bounds = new Rect();
        child.getDrawingRect(bounds);
        home.offsetDescendantRectToMyCoords(child, bounds);
        return new int[]{bounds.centerX(), bounds.centerY()};
    }

    private static void tap(HomeView home, int[] point) {
        long start = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(start, start + 30 * action, action, point[0], point[1], 0);
            home.dispatchTouchEvent(event);
            event.recycle();
        }
        finishAnimation();
    }

    @Test public void clippedGroupOpensAndClosesAtSameScreenCoordinate() {
        HomeView home = compactHome(240, 220);
        DiscoverView discover = ReflectionHelpers.getField(home, "discover");
        ScrollView options = ReflectionHelpers.getField(discover, "options");
        LinearLayout filters = ReflectionHelpers.getField(discover, "filters");
        DiscoverOptionGroup group = (DiscoverOptionGroup) filters.getChildAt(0);
        DiscoverOptionsOverlay overlay = ReflectionHelpers.getField(home, "overlay");
        ListView list = ReflectionHelpers.getField(discover, "list");
        options.scrollTo(0, 1000);
        int[] point = center(home, arrow(group));
        assertTrue(point[1] >= options.getTop() && point[1] < options.getBottom());
        int listTop = list.getTop();
        int listHeight = list.getHeight();
        tap(home, point);
        layout(home, 240, 220);
        assertEquals(View.VISIBLE, overlay.getVisibility());
        ScrollView panel = (ScrollView) overlay.getChildAt(0);
        DiscoverOptionGroup expanded = (DiscoverOptionGroup) panel.getChildAt(0);
        assertEquals(options.getTop(), panel.getTop());
        assertTrue(panel.getScrollY() > 0);
        assertArrayEquals(point, center(home, arrow(expanded)));
        assertEquals(listTop, list.getTop());
        assertEquals(listHeight, list.getHeight());
        tap(home, point);
        assertEquals(View.GONE, overlay.getVisibility());
        DiscoverView.Position position = ReflectionHelpers.getField(discover, "position");
        assertTrue(position.query.filters.isEmpty());
    }

    @Test public void shortClippedOverlayKeepsManualScrollOnLaterLayouts() {
        HomeView home = compactHome(240, 220);
        DiscoverView discover = ReflectionHelpers.getField(home, "discover");
        DiscoverOptionsOverlay overlay = ReflectionHelpers.getField(home, "overlay");
        LinearLayout filters = ReflectionHelpers.getField(discover, "filters");
        ScrollView options = ReflectionHelpers.getField(discover, "options");
        String label = "一行只能容纳一个选项的分类名称";
        DiscoverOptionGroup group = new DiscoverOptionGroup(overlay, "分类",
                Collections.nCopies(3, label), 0, index -> {});
        filters.removeAllViews();
        filters.addView(group, Ui.MATCH, Ui.WRAP);
        layout(home, 240, 220);
        options.scrollTo(0, 1000);
        int[] point = center(home, arrow(group));
        tap(home, point);
        layout(home, 240, 220);
        ScrollView panel = (ScrollView) overlay.getChildAt(0);
        DiscoverOptionGroup expanded = (DiscoverOptionGroup) panel.getChildAt(0);
        assertTrue(expanded.getHeight() <= home.getHeight() - panel.getTop());
        assertTrue(panel.getScrollY() > 0);
        assertArrayEquals(point, center(home, arrow(expanded)));
        panel.scrollTo(0, 0);
        panel.requestLayout();
        layout(home, 240, 220);
        assertEquals(0, panel.getScrollY());
        View first = expanded.getChildAt(0);
        assertEquals(panel.getTop() + first.getHeight() / 2, center(home, first)[1]);
        assertTrue(panel.canScrollVertically(1));
    }

    private void showDetails() {
        // 关闭真实书源，直接向本轮 Results 投递受控快照。
        SharedPreferences.Editor prefs = activity.getSharedPreferences("novel-sources", 0).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(activity)) {
            prefs.putBoolean(source.id + ".enabled", false);
        }
        prefs.apply();
        details = new DiscoverBookSheet(activity, appearance, repository, book(), (hit, editions) -> {
            assertTrue(editions.contains(hit));
            opened.addAll(editions);
        });
        details.show();
        finishAnimation();
        sheet = ReflectionHelpers.getField(details, "sheet");
        choices = ReflectionHelpers.getField(details, "choices");
        action = sheet.getButton(DialogInterface.BUTTON_POSITIVE);
        assertTrue(action.isAttachedToWindow());
        assertEquals("搜索书源", action.getText().toString());
        assertEquals(0, choices.getChildCount());
    }

    private DiscoverSearch.Results search() {
        action.performClick();
        assertEquals("搜索中", action.getText().toString());
        assertFalse(action.isEnabled());
        DiscoverSearch search = ReflectionHelpers.getField(details, "search");
        return ReflectionHelpers.getField(search, "active");
    }

    private NovelSearch.Hit hit(String id, String author) {
        JSONObject rule = new JSONObject(Collections.singletonMap("url", "https://example.org/"));
        NovelSearch.Source source = new NovelSearch.Source(rule, id, "书源" + id,
                "https://example.org/", "https://example.org/", true);
        return new NovelSearch.Hit(source, "作品", author, "https://example.org/" + id, "第十章", "书源简介");
    }

    private NovelSearch.Report report(NovelSearch.Hit... hits) {
        NovelSearch.Report report = new NovelSearch.Report();
        report.hits.addAll(Arrays.asList(hits));
        return report;
    }

    @Test public void firstExactEnablesReadingAndAppendsKeepSelectionAndScroll() {
        showDetails();
        DiscoverSearch.Results request = search();
        NovelSearch.Hit first = hit("1", "作者");
        NovelSearch.Hit second = hit("2", "作者");
        NovelSearch.Hit third = hit("3", "作者");
        request.receive(report(first, second), false);
        assertTrue(action.isEnabled());
        assertEquals("直接阅读", action.getText().toString());
        assertSame(first, choices.selected());
        choices.check(choices.getChildAt(1).getId());
        View root = sheet.getWindow().getDecorView();
        layout(root, 320, 480);
        root.getViewTreeObserver().dispatchOnPreDraw();
        ScrollView scroll = ReflectionHelpers.getField(details, "scroll");
        assertTrue(scroll.getScrollY() > 0);
        scroll.scrollTo(0, 0);
        request.receive(report(third, first, second, first), false);
        layout(root, 320, 480);
        root.getViewTreeObserver().dispatchOnPreDraw();
        assertEquals(0, scroll.getScrollY());
        assertSame(second, choices.selected());
        assertEquals(3, choices.getChildCount());
        TextView intro = ReflectionHelpers.getField(details, "intro");
        assertEquals(book().intro, intro.getText().toString());
        action.performClick();
        assertFalse(sheet.isShowing());
        assertEquals(Arrays.asList(first, second, third), opened);
        request.receive(report(hit("4", "作者")), true);
        assertEquals(3, choices.getChildCount());
    }

    @Test public void retryAndConfirmOnlyOneSameTitleEditionInOriginalSheet() {
        showDetails();
        search().receive(report(), true);
        assertEquals("重新搜索", action.getText().toString());
        TextView status = ReflectionHelpers.getField(details, "status");
        assertTrue(status.getText().toString().contains("启用书源"));
        NovelSearch.Hit candidate = hit("2", "其他作者");
        search().receive(report(hit("1", ""), candidate), true);
        assertTrue(sheet.isShowing());
        assertEquals("确认选择", action.getText().toString());
        assertFalse(action.isEnabled());
        assertNull(choices.selected());
        assertTrue(((TextView) choices.getChildAt(1)).getText().toString().contains("其他作者"));
        choices.check(choices.getChildAt(1).getId());
        action.performClick();
        assertTrue(sheet.isShowing());
        assertTrue(opened.isEmpty());
        assertEquals(1, choices.getChildCount());
        assertSame(candidate, choices.selected());
        action.performClick();
        assertEquals(Collections.singletonList(candidate), opened);
    }

    @Test public void dismissRejectsLateSearchResults() {
        showDetails();
        DiscoverSearch.Results request = search();
        details.close();
        request.receive(report(hit("1", "作者")), true);
        assertEquals(0, choices.getChildCount());
        assertTrue(opened.isEmpty());
    }
}
