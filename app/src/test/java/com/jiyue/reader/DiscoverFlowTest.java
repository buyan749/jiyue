package com.jiyue.reader;

import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ListView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w412dp-h850dp-mdpi")
public class DiscoverFlowTest {
    private static final RankFilter CATEGORY = new RankFilter("category", "分类", "all", "全部", "new", "新书");
    private static final RankQuery QUERY = new RankQuery("fixture", "rank", Collections.emptyMap());
    private static final RankQuery DEFAULT = new RankQuery("fixture", "rank", Collections.singletonMap("category", "all"));
    private final Fixture provider = new Fixture();
    private ActivityController<MainActivity> controller;
    private MainActivity activity;
    private DiscoverRepository repository;
    private DiscoverCache cache;

    private static RankBook book(int rank) {
        String id = String.valueOf(rank);
        return new RankBook("fixture", id, "https://example.org/" + id, rank, "作品" + id, "作者",
                "", "分类", "连载", "10万字", "简介", "", "", "100");
    }

    private static class Fixture implements RankProvider {
        final AtomicInteger requests = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch returned = new CountDownLatch(1);
        volatile boolean block, fail;
        int firstCount = 20;

        @Override public String id() { return "fixture"; }
        @Override public String name() { return "测试榜单"; }
        @Override public List<RankBoard> catalog() {
            return Collections.singletonList(new RankBoard("rank", "作品榜", CATEGORY));
        }
        @Override public RankPage loadPage(RankQuery query, String cursor) throws IOException {
            requests.incrementAndGet();
            started.countDown();
            if (block) {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IOException();
                } catch (InterruptedException e) {
                    // 模拟网络层忽略中断后仍然交付旧响应。
                }
            }
            if (fail) throw new IOException("请求失败");
            List<RankBook> rows = new ArrayList<>();
            int end = cursor == null ? firstCount : cursor.equals("2") ? 40 : 60;
            for (int i = cursor == null ? 1 : end - 20; i <= end; i++) rows.add(book(i));
            returned.countDown();
            return new RankPage(rows, cursor == null ? "2" : null, Collections.singletonList(CATEGORY));
        }
        @Override public RankBook loadDetail(RankBook book) { return book; }
        @Override public byte[] loadCover(RankBook book) { return new byte[0]; }
    }

    @Before public void setup() {
        controller = Robolectric.buildActivity(MainActivity.class);
        activity = controller.get();
        cache = new DiscoverCache(activity.getCacheDir());
        repository = new DiscoverRepository(cache, Collections.singletonList(provider));
        ReflectionHelpers.setStaticField(DiscoverRepository.class, "instance", repository);
        controller.setup();
    }

    @After public void teardown() {
        provider.release.countDown();
        controller.pause().stop().destroy();
        ReflectionHelpers.setStaticField(DiscoverRepository.class, "instance", null);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            shadowOf(Looper.getMainLooper()).idle();
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("等待状态超时");
    }

    @Test public void cacheSeparatesQueriesPreservesRanksAndIgnoresDamagedEntries() throws Exception {
        RankQuery other = new RankQuery("fixture", "rank", Collections.singletonMap("category", "new"));
        cache.save(QUERY, new RankPage(Collections.singletonList(book(12)), "next", Collections.singletonList(CATEGORY)));
        assertNull(cache.load(other));
        assertEquals(12, cache.load(QUERY).books.get(0).rank);
        cache.save(other, new RankPage(Collections.emptyList(), null, Collections.singletonList(CATEGORY)));
        assertTrue(cache.load(other).books.isEmpty());
        cache.saveDetail(book(1));
        RankBook row = new RankBook("fixture", "1", book(1).url, 42, "", "", "", "", "", "", "", "", "", "30");
        assertEquals(42, cache.detail(row).rank);
        assertEquals("30", cache.detail(row).score);
        File folder = new File(activity.getCacheDir(), "discover/v1");
        for (File file : folder.listFiles()) {
            if (file.getName().startsWith("list-")) Files.write(file.toPath(), new byte[]{1, 2, 3});
        }
        assertNull(cache.load(QUERY));
    }

    @Test public void observersShareDefaultQueryAndPageAndFailurePreservesRows() throws Exception {
        provider.block = true;
        AtomicReference<DiscoverRepository.State> first = new AtomicReference<>();
        AtomicReference<DiscoverRepository.State> second = new AtomicReference<>();
        Runnable a = repository.observe(QUERY, first::set);
        RankQuery explicit = new RankQuery("fixture", "rank", Collections.singletonMap("category", "all"));
        Runnable b = repository.observe(explicit, second::set);
        await(() -> provider.started.getCount() == 0);
        assertEquals(1, provider.requests.get());
        provider.release.countDown();
        await(() -> !first.get().loading);
        assertEquals(20, second.get().books.size());
        repository.more(QUERY);
        repository.more(explicit);
        await(() -> !first.get().loading);
        assertEquals(40, first.get().books.size());
        assertEquals(2, provider.requests.get());
        provider.fail = true;
        repository.refresh(QUERY);
        await(() -> !first.get().loading);
        assertFalse(first.get().error.isEmpty());
        assertEquals(40, first.get().books.size());
        a.run();
        b.run();
        Runnable c = repository.observe(QUERY, first::set);
        assertEquals(3, provider.requests.get());
        c.run();
    }

    @Test public void cancelRejectsLateResponsesAndReenableRequiresManualRefresh() throws Exception {
        provider.block = true;
        AtomicReference<DiscoverRepository.State> first = new AtomicReference<>();
        repository.observe(QUERY, first::set);
        await(() -> provider.started.getCount() == 0);
        repository.cancel("fixture");
        provider.release.countDown();
        AtomicReference<DiscoverRepository.State> second = new AtomicReference<>();
        Runnable cancel = repository.observe(QUERY, second::set);
        await(() -> !second.get().loading);
        assertEquals(1, provider.requests.get());
        assertTrue(second.get().books.isEmpty());
        assertTrue(second.get().error.contains("刷新"));
        repository.refresh(QUERY);
        await(() -> !second.get().loading);
        assertEquals(2, provider.requests.get());
        assertEquals(20, second.get().books.size());
        assertTrue(first.get().loading);
        cancel.run();
    }

    @Test public void blockedQueriesDoNotPreventAnotherSiteFromLoading() throws Exception {
        provider.block = true;
        RankProvider healthy = new RankProvider() {
            @Override public String id() { return "healthy"; }
            @Override public String name() { return "其他站点"; }
            @Override public List<RankBoard> catalog() { return provider.catalog(); }
            @Override public RankPage loadPage(RankQuery query, String cursor) {
                RankBook row = new RankBook(id(), "1", "https://example.org/1", 1, "作品", "作者",
                        "", "", "", "", "", "", "", "");
                return new RankPage(Collections.singletonList(row), null, Collections.singletonList(CATEGORY));
            }
            @Override public RankBook loadDetail(RankBook book) { return book; }
            @Override public byte[] loadCover(RankBook book) { return new byte[0]; }
        };
        DiscoverRepository shared = new DiscoverRepository(cache, Arrays.asList(provider, healthy));
        Runnable first = shared.observe(QUERY, state -> {});
        RankQuery other = new RankQuery("fixture", "rank", Collections.singletonMap("category", "new"));
        Runnable second = shared.observe(other, state -> {});
        await(() -> provider.requests.get() == 2);
        AtomicReference<DiscoverRepository.State> result = new AtomicReference<>();
        Runnable third = shared.observe(new RankQuery("healthy", "rank", Collections.emptyMap()), result::set);
        await(() -> !result.get().loading);
        assertEquals(1, provider.release.getCount());
        assertEquals("healthy/1", result.get().books.get(0).key());
        first.run();
        second.run();
        third.run();
        shared.cancel("fixture");
    }

    @Test public void cancelledSlowSiteCannotBlockAnotherSitesDetailsAndCovers() throws Exception {
        CountDownLatch blocked = new CountDownLatch(5);
        CountDownLatch release = new CountDownLatch(1);
        RankProvider slow = new Fixture() {
            private void waitForNetwork() {
                blocked.countDown();
                while (release.getCount() != 0) {
                    try {
                        if (!release.await(10, TimeUnit.SECONDS)) return;
                    } catch (InterruptedException ignored) {
                        // 模拟已取消的连接仍在等待响应。
                    }
                }
            }

            @Override public RankBook loadDetail(RankBook book) {
                waitForNetwork();
                return book;
            }

            @Override public byte[] loadCover(RankBook book) {
                waitForNetwork();
                return new byte[0];
            }
        };
        AtomicInteger detailCalls = new AtomicInteger();
        AtomicInteger coverCalls = new AtomicInteger();
        RankProvider healthy = new Fixture() {
            @Override public String id() { return "healthy"; }
            @Override public RankBook loadDetail(RankBook book) {
                detailCalls.incrementAndGet();
                return book.withDetail("完整标题", "作者", "", "", "", "", "", "", "");
            }
            @Override public byte[] loadCover(RankBook book) {
                coverCalls.incrementAndGet();
                return android.util.Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0l"
                        + "EQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=", android.util.Base64.DEFAULT);
            }
        };
        DiscoverRepository shared = new DiscoverRepository(cache, Arrays.asList(slow, healthy));
        AtomicInteger stale = new AtomicInteger();
        try {
            for (int i = 1; i <= 3; i++) {
                RankBook row = book(i).withDetail("", "", "https://example.org/cover/" + i,
                        "", "", "", "", "", "");
                if (i <= 2) shared.observeDetail(row, true, hit -> stale.incrementAndGet());
                shared.observeCover(row, bitmap -> stale.incrementAndGet());
            }
            await(() -> blocked.getCount() == 0);
            shared.cancel("fixture");
            RankBook row = new RankBook("healthy", "1", "https://example.org/1", 1, "", "",
                    "https://example.org/cover/1", "", "", "", "", "", "", "");
            AtomicReference<RankBook> detail = new AtomicReference<>();
            AtomicReference<android.graphics.Bitmap> cover = new AtomicReference<>();
            shared.observeDetail(row, true, detail::set);
            shared.observeDetail(row, true, detail::set);
            shared.observeCover(row, cover::set);
            shared.observeCover(row, cover::set);
            await(() -> detail.get() != null && cover.get() != null);
            assertEquals(1, release.getCount());
            assertEquals("完整标题", detail.get().title);
            assertEquals(1, detailCalls.get());
            assertEquals(1, coverCalls.get());
            assertEquals(0, stale.get());
        } finally {
            release.countDown();
        }
    }

    @Test public void authorMayArriveBeforeOrAfterSearchAndCancellationRejectsLateReports() throws Exception {
        RankBook missing = new RankBook("fixture", "1", book(1).url, 1, "作品1", "", "", "",
                "", "", "", "", "", "");
        JSONObject rule = new JSONObject().put("url", "https://example.org/").put("name", "测试");
        NovelSearch.Source source = new NovelSearch.Source(rule, "a", "https://example.org/", true);
        NovelSearch.Report report = new NovelSearch.Report();
        report.hits.add(new NovelSearch.Hit(source, "作品1", "作者", "https://example.org/1", ""));
        for (boolean detailFirst : new boolean[]{false, true}) {
            List<String> events = new ArrayList<>();
            DiscoverSearch.Results results = new DiscoverSearch.Results(missing, true,
                    hits -> events.add("exact"), hits -> events.add("fallback"), events::add);
            if (detailFirst) results.detailFinished(book(1));
            results.receive(report, true);
            if (!detailFirst) {
                assertTrue(events.isEmpty());
                results.detailFinished(book(1));
            }
            assertEquals(Collections.singletonList("exact"), events);
        }
        List<String> events = new ArrayList<>();
        DiscoverSearch.Results failed = new DiscoverSearch.Results(missing, true,
                hits -> events.add("exact"), hits -> events.add("fallback"), events::add);
        failed.receive(report, true);
        failed.detailFinished(null);
        assertEquals(Collections.singletonList("fallback"), events);
        DiscoverSearch.Results cancelled = new DiscoverSearch.Results(missing, true,
                hits -> events.add("exact"), hits -> events.add("fallback"), events::add);
        cancelled.receive(report, false);
        cancelled.cancel();
        cancelled.detailFinished(book(1));
        cancelled.receive(report, true);
        assertEquals(Collections.singletonList("fallback"), events);
    }

    @Test public void exactMatchesAndFallbackAreSeparateAndLabelsUseStableIds() throws Exception {
        JSONObject rule = new JSONObject().put("url", "https://example.org/").put("name", "测试");
        NovelSearch.Source a = new NovelSearch.Source(rule, "a", "同名（https://a.example/）",
                "https://example.org/", "https://a.example/", true);
        NovelSearch.Source b = new NovelSearch.Source(rule, "b", "同名 (b.example)",
                "https://example.org/", "https://b.example/", true);
        NovelSearch.Source c = new NovelSearch.Source(rule, "c", "https://c.example/",
                "https://example.org/", "https://c.example/", true);
        SourceDisplayName names = new SourceDisplayName(Arrays.asList(c, b, a));
        assertEquals("同名 1", names.get(a));
        assertEquals("同名 2", names.get(b));
        assertEquals("书源 1", names.get(c));
        NovelSearch.Report report = new NovelSearch.Report();
        report.hits.add(new NovelSearch.Hit(a, "作品１", "作 者", "https://a.example/1", ""));
        report.hits.add(new NovelSearch.Hit(b, "作品1", "其他作者", "https://b.example/2", ""));
        report.hits.add(new NovelSearch.Hit(c, "作品1", "", "https://c.example/3", ""));
        report.hits.add(new NovelSearch.Hit(c, "作品1续集", "作者", "https://c.example/4", ""));
        assertEquals(Collections.singletonList(report.hits.get(0)), DiscoverSearch.match(book(1), report, true));
        assertEquals(3, DiscoverSearch.match(book(1), report, false).size());
    }

    @Test public void generatedLabelsAvoidExistingNamesAndAreIndependentOfArrivalOrder() throws Exception {
        JSONObject rule = new JSONObject().put("url", "https://example.org/").put("name", "测试");
        List<NovelSearch.Source> sources = new ArrayList<>();
        String[] names = {"https://a.example", "书源 1", "b.example", "书源", "书源", "同名", "同名", "同名 1"};
        for (int i = 0; i < names.length; i++) {
            sources.add(new NovelSearch.Source(rule, String.valueOf(i), names[i],
                    "https://example.org/", "https://example.org/", true));
        }
        SourceDisplayName first = new SourceDisplayName(sources);
        assertEquals("书源 1", first.get(sources.get(1)));
        assertEquals("同名 1", first.get(sources.get(7)));
        Collections.reverse(sources);
        SourceDisplayName reverse = new SourceDisplayName(sources);
        java.util.Set<String> labels = new java.util.HashSet<>();
        for (NovelSearch.Source source : sources) {
            assertEquals(first.get(source), reverse.get(source));
            assertTrue(labels.add(first.get(source)));
        }
    }

    @Test public void discoveryChapterTextHidesSourceAddresses() {
        RankBook row = new RankBook("fixture", "1", book(1).url, 1, "作品", "作者", "", "", "",
                "", "", "第九章 https://example.org/9", "", "");
        DiscoverBookSheet sheet = new DiscoverBookSheet(activity, new ReadingSettings(activity),
                repository, row, (hit, editions) -> {});
        sheet.show();
        android.widget.TextView latest = ReflectionHelpers.getField(sheet, "latest");
        assertEquals("最新章节 · 第九章 站点地址", latest.getText().toString());
        sheet.close();
    }

    private static void layoutHome(HomeView home) {
        home.measure(View.MeasureSpec.makeMeasureSpec(412, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        home.layout(0, 0, 412, 800);
    }

    private static void swipe(HomeView home, int start, int end) {
        long time = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
            float x = action == MotionEvent.ACTION_DOWN ? start : end;
            long at = time + (action == MotionEvent.ACTION_DOWN ? 0 : action == MotionEvent.ACTION_MOVE ? 20 : 40);
            MotionEvent event = MotionEvent.obtain(time, at, action, x, 500, 0);
            home.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    @Test public void emptyShelfSwipeAndReaderRotationRestoreDiscoveryPosition() throws Exception {
        provider.block = true;
        provider.firstCount = 10;
        List<RankBook> cached = new ArrayList<>();
        for (int i = 1; i <= 40; i++) cached.add(book(i));
        cache.save(DEFAULT, new RankPage(cached, "3", Collections.singletonList(CATEGORY)));
        HomeView home = ReflectionHelpers.getField(activity, "home");
        HomeView.Session session = ReflectionHelpers.getField(activity, "homeSession");
        layoutHome(home);
        assertFalse(session.discovery);
        assertEquals(0, provider.requests.get());
        swipe(home, 350, 70);
        assertTrue(session.discovery);
        DiscoverView discover = ReflectionHelpers.getField(home, "discover");
        ListView list = ReflectionHelpers.getField(discover, "list");
        await(() -> provider.started.getCount() == 0 && list.getAdapter().getCount() > 20);
        layoutHome(home);
        assertTrue(list.getHeight() > 0);
        assertTrue(list.getChildCount() > 0);
        int rowHeight = list.getChildAt(0).getHeight();
        assertTrue(rowHeight > 0);
        for (int i = 0; i < 12; i++) list.scrollListBy(rowHeight);
        list.scrollListBy(12);
        assertTrue(list.getFirstVisiblePosition() > 9);
        String anchor = ((RankBook) list.getItemAtPosition(list.getFirstVisiblePosition())).key();
        int offset = list.getChildAt(0).getTop();
        home.save();
        assertEquals(anchor, session.position.anchor);
        int selected = list.getFirstVisiblePosition();
        list.performItemClick(list.getChildAt(0), selected, list.getAdapter().getItemId(selected));
        provider.release.countDown();
        await(() -> provider.returned.getCount() == 0);
        DiscoverBookSheet sheet = ReflectionHelpers.getField(discover, "bookSheet");
        sheet.close();
        File file = new File(activity.getCacheDir(), "fixture.txt");
        Files.write(file.toPath(), "第一章 测试\n这是一段测试正文。".getBytes(StandardCharsets.UTF_8));
        String id = String.join("", Collections.nCopies(64, "a"));
        BookImporter.index(file, Book.library(activity), file.getName(), "text/plain", id);
        ReflectionHelpers.callInstanceMethod(activity, "openStored", ReflectionHelpers.ClassParameter.from(String.class, id));
        await(() -> ReflectionHelpers.getField(activity, "reader") != null);
        controller.recreate();
        activity = controller.get();
        await(() -> ReflectionHelpers.getField(activity, "reader") != null);
        activity.onBackPressed();
        HomeView restored = ReflectionHelpers.getField(activity, "home");
        HomeView.Session target = ReflectionHelpers.getField(activity, "homeSession");
        assertTrue(target.discovery);
        layoutHome(restored);
        DiscoverView restoredDiscovery = ReflectionHelpers.getField(restored, "discover");
        ListView restoredList = ReflectionHelpers.getField(restoredDiscovery, "list");
        assertTrue(restoredList.getHeight() > 0);
        assertEquals(anchor, ((RankBook) restoredList.getItemAtPosition(restoredList.getFirstVisiblePosition())).key());
        assertEquals(offset, restoredList.getChildAt(0).getTop());
        assertEquals(1, provider.requests.get());
        AtomicReference<DiscoverRepository.State> state = new AtomicReference<>();
        Runnable stop = repository.observe(QUERY, state::set);
        assertEquals(40, state.get().books.size());
        repository.more(QUERY);
        await(() -> !state.get().loading);
        assertEquals(60, state.get().books.size());
        repository.refresh(QUERY);
        await(() -> !state.get().loading);
        assertEquals(10, state.get().books.size());
        stop.run();
        swipe(restored, 70, 350);
        assertFalse(target.discovery);
    }
}
