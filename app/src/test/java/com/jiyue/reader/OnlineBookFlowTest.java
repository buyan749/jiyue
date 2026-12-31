package com.jiyue.reader;

import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w412dp-h850dp-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class OnlineBookFlowTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch lastChapterRequested = new CountDownLatch(1);
    private final CountDownLatch allowLastChapter = new CountDownLatch(1);
    private final CountDownLatch allowCover = new CountDownLatch(1);
    private final CountDownLatch allowIntro = new CountDownLatch(1);
    private final CountDownLatch allowChapterContinuation = new CountDownLatch(1);
    private final CountDownLatch fourthChapterRequested = new CountDownLatch(1);
    private final CountDownLatch allowDirectoryContinuation = new CountDownLatch(1);
    private ExecutorService parallelSite;
    private byte[] coverPng;
    private boolean eightChapterFixture;
    private boolean shortChapterFixture, longThirdChapter;
    private boolean holdFinalChapter, holdFourthChapter, holdSecondChapter;
    private boolean alternateSourceFixture;
    private boolean unavailableChapter503;
    private boolean firstChapterFailureFixture;
    private final Set<Integer> unavailableChapters = Collections.synchronizedSet(new HashSet<>());
    private SSLServerSocket server;
    private Thread siteThread;
    private volatile IOException serverError;
    private SSLSocketFactory previousFactory;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    @After public void close() throws Exception {
        allowDirectoryContinuation.countDown();
        allowChapterContinuation.countDown();
        allowLastChapter.countDown();
        allowCover.countDown();
        allowIntro.countDown();
        try {
            if (controller != null) controller.pause().stop().destroy();
        } finally {
            if (previousFactory != null) HttpsURLConnection.setDefaultSSLSocketFactory(previousFactory);
            if (server != null) server.close();
            if (siteThread != null) siteThread.join(5000);
            if (parallelSite != null) parallelSite.shutdownNow();
        }
    }

    @Test public void searchTwoSourcesSelectEditionRotateDuringDownloadAndReopenFromShelfOffline() throws Exception {
        // Block a chapter beyond the two-chapter prefetch window so only the download owns it.
        eightChapterFixture = true;
        alternateSourceFixture = true;
        holdFinalChapter = true;
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        SharedPreferences.Editor fixture = activity.getSharedPreferences("novel-sources", MainActivity.MODE_PRIVATE).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(activity)) {
            boolean local = source.id.equals("so-2") || source.id.equals("so-10");
            fixture.putBoolean(source.id + ".enabled", local);
            if (local) fixture.putString(source.id + ".url", source.id.equals("so-2") ? site + "shuhaige/" : site);
        }
        fixture.apply();

        click("搜索书名或作者");
        ((EditText) view(EditText.class::isInstance)).setText("林舟");
        click("搜索");
        await(() -> label("找到 2 条结果") != null);
        assertTrue(requests.contains("POST /shuhaige/search.html"));
        assertTrue(requests.contains("POST /s.php"));
        ListView results = (ListView) view(ListView.class::isInstance);
        assertEquals(2, results.getCount());
        assertEquals("2 / 2 个书源成功  ▾", results.getItemAtPosition(1));
        await(() -> findText(results, "渔村少年收到了一封...") != null);
        await(() -> findText(results, "最新章节：第四章 替代") != null);
        assertFalse(requests.contains("GET /shuhaige/b/3"));
        chooseFirst(results);
        ActionSheet details = (ActionSheet) ShadowDialog.getLatestDialog();
        View panel = details.getWindow().getDecorView();
        RadioGroup editions = (RadioGroup) find(panel, RadioGroup.class::isInstance);
        assertEquals(2, editions.getChildCount());
        await(() -> findText(editions, "最新章节：第四章 替代") != null
                && findText(editions, "最新章节：第八章 出港") != null);
        await(() -> findText(panel, "渔村少年收到了一封来自远海的信。") != null);
        assertEquals(1, Collections.frequency(requests, "GET /shuhaige/other/"));
        assertFalse(requests.contains("GET /chapter/1"));
        RadioButton chosen = (RadioButton) find(editions, v -> v instanceof RadioButton
                && ((RadioButton) v).getText().toString().startsWith("笔趣阁365"));
        assertNotNull(chosen);
        editions.check(chosen.getId());
        await(() -> findText(panel, "第一章正文") != null);
        assertNull(findText(panel, "渔村少年收到了一封来自远海的信。"));
        assertTrue(requests.contains("GET /book/7/"));
        assertEquals(1, Collections.frequency(requests, "GET /newbook/7/"));
        assertEquals(1, requestCount("GET /chapter/1"));
        assertTrue(new Library(activity).books().isEmpty());
        assertNull(details.getButton(DialogInterface.BUTTON_NEUTRAL));
        details.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Library shelf = new Library(activity);
        await(() -> !shelf.active().isEmpty() && label("第一章 出港") != null);
        assertTrue(shelf.books().isEmpty());
        assertNull(label("下载"));
        assertNull(label("加书架"));
        openReadingMenu();
        View download = label("下载"), add = label("加书架");
        assertNotNull(download);
        assertNotNull(add);
        int[] left = new int[2], right = new int[2];
        download.getLocationOnScreen(left);
        add.getLocationOnScreen(right);
        assertTrue(left[0] + download.getWidth() <= right[0]);
        assertEquals(left[1], right[1]);
        assertTrue(right[0] > activity.findViewById(android.R.id.content).getWidth() / 2);
        click("下载");
        ActionSheet ranges = (ActionSheet) ShadowDialog.getLatestDialog();
        assertEquals("下载全本", ranges.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        ranges.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        await(() -> lastChapterRequested.getCount() == 0 && label("下载中") != null);
        assertFalse(label("下载中").isEnabled());
        controller.recreate();
        activity = controller.get();
        await(() -> label("下载中") != null);
        assertTrue(shelf.books().isEmpty());
        allowLastChapter.countDown();

        await(() -> label("已下载") != null);
        assertFalse(label("已下载").isEnabled());
        assertTrue(shelf.books().isEmpty());
        assertEquals("离线", shelf.format(shelf.active()));
        Book book = Book.load(activity, shelf.active());
        assertEquals("海上来信", book.title);
        assertEquals(8, book.chapterCount());
        for (int i = 1; i <= book.chapterCount(); i++) {
            assertTrue(book.readLocalText(i - 1).startsWith("第" + chineseNumber(i) + "章正文。"));
            assertEquals(1, requestCount("GET /chapter/" + i));
        }

        server.close();
        shelf.selectGroup(shelf.createGroup("其他书"));
        click("加书架");
        assertEquals(Collections.singletonList(book.id), shelf.books());
        assertNotNull(label("去书架"));
        assertNotNull(label("已下载"));
        assertNotNull(label("第一章 出港"));
        click("去书架");
        assertEquals("", shelf.active());
        assertEquals(1, ((ListView) view(ListView.class::isInstance)).getCount());
        controller.pause().stop().destroy();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        ListView books = (ListView) view(ListView.class::isInstance);
        assertEquals(1, books.getCount());
        chooseFirst(books);
        await(() -> label("第一章 出港") != null);
        assertEquals(book.id, new Library(activity).active());
        openReadingMenu();
        assertNotNull(label("去书架"));
        assertNotNull(label("已下载"));
        assertNull(label("加书架"));
    }

    @Test public void directReadingBoundsPrefetchAndCurrentChapterDownloadKeepsSourceBackedEarlierChapters() throws Exception {
        eightChapterFixture = true;
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        SharedPreferences.Editor fixture = activity.getSharedPreferences("novel-sources", MainActivity.MODE_PRIVATE).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(activity)) {
            boolean local = source.id.equals("so-2") || source.id.equals("so-10");
            fixture.putBoolean(source.id + ".enabled", local);
            if (local) fixture.putString(source.id + ".url", source.id.equals("so-2") ? site + "shuhaige/" : site);
        }
        fixture.apply();

        click("搜索书名或作者");
        ((EditText) view(EditText.class::isInstance)).setText("林舟");
        click("搜索");
        await(() -> label("找到 2 条结果") != null);
        ListView results = (ListView) view(ListView.class::isInstance);
        await(() -> findText(results, "渔村少年收到了一封...") != null);
        chooseFirst(results);
        ActionSheet details = (ActionSheet) ShadowDialog.getLatestDialog();
        View panel = details.getWindow().getDecorView();
        RadioGroup editions = (RadioGroup) find(panel, RadioGroup.class::isInstance);
        RadioButton chosen = (RadioButton) find(editions, v -> v instanceof RadioButton
                && ((RadioButton) v).getText().toString().startsWith("笔趣阁365"));
        assertNotNull(chosen);
        editions.check(chosen.getId());
        await(() -> findText(panel, "第一章正文") != null);
        assertNull(findText(panel, "详情摘录以后的最后一段"));
        assertEquals(1, requestCount("GET /chapter/1"));
        int beforeReading = chapterRequests().size();
        assertEquals("直接阅读", details.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        details.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        idle();
        await(() -> label("第一章 出港") != null);
        await(() -> requests.contains("GET /chapter/1") && requests.contains("GET /chapter/2")
                && requests.contains("GET /chapter/3"));
        List<String> directReads = chapterRequests();
        List<String> directWindow = directReads.subList(beforeReading, directReads.size());
        assertEquals(2, directWindow.size());
        assertEquals(1, requestCount("GET /chapter/1"));
        for (int i = 2; i <= 3; i++) assertEquals(1,
                Collections.frequency(directWindow, "GET /chapter/" + i));
        int chapterTwoReads = Collections.frequency(requests, "GET /chapter/2");
        assertTrue(new Library(activity).books().isEmpty());
        Book opened = Book.load(activity, new Library(activity).active());
        assertEquals(8, opened.chapterCount());
        assertTrue(opened.readChapter(0).endsWith("详情摘录以后的最后一段。"));

        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        reader.goToPosition(0, .5f);
        reader.flushPosition();
        String bookId = new Library(activity).active();
        int savedOffset = new Library(activity).offset(bookId);
        assertTrue(savedOffset > 0);
        unavailableChapters.add(4);
        assertTrue(reader.performClick());
        idle();
        click("目录");
        ListView directory = (ListView) view(ListView.class::isInstance);
        directory.performItemClick(directory.getAdapter().getView(3, null, directory), 3,
                directory.getItemIdAtPosition(3));
        await(() -> ShadowDialog.getLatestDialog() != null && ShadowDialog.getLatestDialog() != details
                && "重试当前书源".contentEquals(((ActionSheet) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_NEUTRAL).getText()));
        assertEquals(0, new Library(activity).chapter(bookId));
        assertEquals(savedOffset, new Library(activity).offset(bookId));
        assertNotNull(label("第一章 出港"));
        unavailableChapters.remove(4);
        ActionSheet readError = (ActionSheet) ShadowDialog.getLatestDialog();
        readError.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        await(() -> label("第四章 出港") != null);

        View reading = view(v -> v instanceof ReadingView);
        assertNotNull(reading);
        assertTrue(reading.performClick());
        idle();
        click("目录");
        directory = (ListView) view(ListView.class::isInstance);
        assertEquals(8, directory.getCount());
        directory.performItemClick(directory.getAdapter().getView(4, null, directory), 4,
                directory.getItemIdAtPosition(4));
        await(() -> label("第五章 出港") != null);

        openReadingMenu();
        click("下载");
        ActionSheet download = (ActionSheet) ShadowDialog.getLatestDialog();
        assertTrue(download.getButton(DialogInterface.BUTTON_NEUTRAL).getText().toString().startsWith("从当前章"));
        download.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        idle();
        await(() -> requests.contains("GET /chapter/8"));
        for (int i = 5; i <= 8; i++) assertEquals(1, Collections.frequency(requests, "GET /chapter/" + i));
        Book onlineBook = Book.load(activity, new Library(activity).active());
        await(() -> Book.chapterFile(onlineBook.directory(), 7).isFile());
        for (int i = 4; i < 8; i++) assertTrue(Book.chapterFile(onlineBook.directory(), i).isFile());
        await(() -> label("下载") != null && label("下载").isEnabled());
        assertNull(label("已下载"));
        assertTrue(new Library(activity).books().isEmpty());
        assertNotNull(label("第五章 出港"));
        click("收起阅读菜单");

        reading = view(v -> v instanceof ReadingView);
        assertNotNull(reading);
        assertTrue(reading.performClick());
        idle();
        click("目录");
        directory = (ListView) view(ListView.class::isInstance);
        directory.performItemClick(directory.getAdapter().getView(3, null, directory), 3,
                directory.getItemIdAtPosition(3));
        await(() -> label("第四章 出港") != null);
        await(() -> requests.contains("GET /chapter/4"));
        assertEquals(2, Collections.frequency(requests, "GET /chapter/4"));

        reading = view(v -> v instanceof ReadingView);
        assertNotNull(reading);
        assertTrue(reading.performClick());
        idle();
        click("目录");
        directory = (ListView) view(ListView.class::isInstance);
        directory.performItemClick(directory.getAdapter().getView(1, null, directory), 1,
                directory.getItemIdAtPosition(1));
        await(() -> label("第二章 出港") != null);
        idle();
        assertEquals(chapterTwoReads, Collections.frequency(requests, "GET /chapter/2"));
        reader = (ReadingView) view(ReadingView.class::isInstance);
        reader.goToPosition(1, .5f);
        reader.flushPosition();
        bookId = new Library(activity).active();
        assertEquals(1, new Library(activity).chapter(bookId));
        assertTrue(new Library(activity).offset(bookId) > 0);
        server.close();
        openReadingMenu();
        click("加书架");
        click("去书架");
        ListView shelf = (ListView) view(ListView.class::isInstance);
        chooseFirst(shelf);
        await(() -> label("第二章 出港") != null);
        assertEquals(1, new Library(activity).chapter(bookId));
        assertTrue(new Library(activity).offset(bookId) > 0);
    }

    @Test public void directReadingShowsFirstPartWhileContinuationIsBlockedAndCachesOnlyCompleteText() throws Exception {
        // The site must accept other requests while part two is blocked, so an early prefetch is observable.
        parallelSite = Executors.newFixedThreadPool(4);
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/shuhaige/";
        SharedPreferences.Editor sources = activity.getSharedPreferences("novel-sources", MainActivity.MODE_PRIVATE).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(activity)) {
            boolean chosen = source.id.equals("so-2");
            sources.putBoolean(source.id + ".enabled", chosen);
            if (chosen) sources.putString(source.id + ".url", site);
        }
        sources.apply();
        NovelSearch.Source source = NovelSearch.loadSources(activity).get(0);
        String bookId = NovelDownloader.stableBookId(new NovelSearch.Hit(source, "海上来信", "林舟", site + "other/", ""));
        File cachedFirst = new File(new File(new File(activity.getCacheDir(), "online-chapters"), bookId), "0.txt");
        Library shelf = new Library(activity);

        click("搜索书名或作者");
        ((EditText) view(EditText.class::isInstance)).setText("林舟");
        click("搜索");
        await(() -> label("找到 1 条结果") != null);
        chooseFirst((ListView) view(ListView.class::isInstance));
        ActionSheet details = (ActionSheet) ShadowDialog.getLatestDialog();
        details.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        int previewOffset;
        try {
            await(() -> requests.contains("GET /shuhaige/parts/1b") && readerContains("桅顶的蓝旗升了起来"));
            ReadingView provisional = (ReadingView) view(ReadingView.class::isInstance);
            provisional.goToPosition(0, .5f);
            previewOffset = ((ReaderPages) find(provisional, ReaderPages.class::isInstance)).position();
            assertTrue(previewOffset > 0);
            assertTrue(shelf.books().isEmpty());
            assertFalse(cachedFirst.exists());
            assertEquals(1, requestCount("GET /shuhaige/parts/1"));
            assertFalse(requests.contains("GET /shuhaige/parts/2"));
            assertFalse(requests.contains("GET /shuhaige/parts/3"));
        } finally {
            allowChapterContinuation.countDown();
        }

        await(() -> cachedFirst.isFile() && bookId.equals(shelf.active()));
        Book book = Book.load(activity, bookId);
        String complete = book.readChapter(0);
        assertTrue(complete.startsWith("桅顶的蓝旗升了起来"));
        assertTrue(complete.endsWith("岸边最后一盏灯熄灭了。"));
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        assertEquals(previewOffset, ((ReaderPages) find(reader, ReaderPages.class::isInstance)).position());
        reader.flushPosition();
        assertEquals(previewOffset, shelf.offset(bookId));
        reader.goToPosition(0, 1f);
        await(() -> readerContains("岸边最后一盏灯熄灭了"));
        reader.flushPosition();
        int savedAt = shelf.offset(bookId);
        assertTrue(savedAt > complete.indexOf("岸边最后一盏灯"));

        assertTrue(shelf.books().isEmpty());
        openReadingMenu();
        click("加书架");
        click("去书架");
        server.close();
        chooseFirst((ListView) view(ListView.class::isInstance));
        await(() -> readerContains("岸边最后一盏灯熄灭了"));
        assertEquals(savedAt, shelf.offset(bookId));
        assertEquals(1, requestCount("GET /shuhaige/parts/1"));
        assertEquals(1, requestCount("GET /shuhaige/parts/1b"));
    }

    @Test public void failedDownloadCanBeRetriedAndLeavingTheReaderKeepsTheShelfEmpty() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        String id = String.join("", Collections.nCopies(64, "b"));
        File dir = new File(Book.library(app), id);
        Files.createDirectories(dir.toPath());
        Book.writeOnlineIndex(new File(dir, "index"), "试读", Arrays.asList("第一章", "第二章"),
                Arrays.asList("one", "two"));
        Files.write(Book.chapterFile(dir, 0).toPath(), "试读正文。".getBytes(StandardCharsets.UTF_8));
        // The source is unavailable and the second chapter has no local copy.
        Library library = new Library(app);
        library.opened(Book.load(app, id), false);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        await(() -> readerContains("试读正文"));
        openReadingMenu();
        click("下载");
        ((ActionSheet) ShadowDialog.getLatestDialog()).getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        await(() -> BookRangeDownload.snapshot(id) != null && BookRangeDownload.snapshot(id).error != null
                && label("下载") != null && label("下载").isEnabled());
        assertNull(label("已下载"));
        assertNotNull(label("加书架"));
        // A complete cached chapter can be promoted on retry without contacting the source.
        File cache = new File(app.getCacheDir(), "online-chapters/" + id);
        Files.createDirectories(cache.toPath());
        Files.write(Book.chapterFile(cache, 1).toPath(), "第二章正文。".getBytes(StandardCharsets.UTF_8));
        click("下载");
        ((ActionSheet) ShadowDialog.getLatestDialog()).getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        await(() -> label("已下载") != null);
        assertTrue(Book.chapterFile(dir, 1).isFile());
        click("返回书架");
        assertTrue(library.books().isEmpty());
        assertEquals("", library.active());
        assertNotNull(label("选择文件"));
    }

    private Book prepareListeningBook(android.content.Context context) throws Exception {
        return prepareListeningBook(context, "test-listen");
    }

    private Book prepareListeningBook(android.content.Context context, String sourceId) throws Exception {
        startSite();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        NovelSearch.Source original = NovelSearch.loadSources(context).stream()
                .filter(source -> source.id.equals("so-10")).findFirst().get();
        NovelSearch.Source source = new NovelSearch.Source(original.rule, sourceId, site, true);
        NovelSearch.Hit hit = new NovelSearch.Hit(source, "海上来信", "林舟", site + "book/7/", "");
        String id = NovelDownloader.stableBookId(hit);
        NovelDownloader.prepareOnlineAt(context, hit, id);
        return Book.load(context, id);
    }

    private Book openShortReader(ReadingSettings.Flip flip) throws Exception {
        return openShortReader(flip, "test-listen");
    }

    private Book openShortReader(ReadingSettings.Flip flip, String sourceId) throws Exception {
        eightChapterFixture = shortChapterFixture = true;
        Context app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("flip", flip.name()).apply();
        Book book = prepareListeningBook(app, sourceId);
        new Library(app).opened(book);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        awaitReader(() -> label("第一章 出港") != null && requestCount("GET /chapter/3") == 1);
        return book;
    }

    private ReadingView startAutoRead(boolean manual) throws InterruptedException {
        openReadingMenu();
        click("设置");
        // Keep Choreographer paused for tests that advance the target directly.
        ReflectionHelpers.setField(activity, "touching", manual);
        click("自动阅读");
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        if (manual) awaitReader(() -> reader.autoReadHeight() > 0);
        return reader;
    }

    private Book openShortAutoReader(ReadingSettings.Flip flip) throws Exception {
        Book book = openShortReader(flip);
        startAutoRead(true);
        return book;
    }

    private void awaitReader(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        do {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS);
            if (serverError != null) throw new AssertionError("测试站点未完成请求", serverError);
            if (condition.getAsBoolean()) return;
            Thread.yield();
        } while (System.nanoTime() < deadline);
        fail("等待读取界面超时，已收到的请求为 " + requests);
    }

    private AutoReadController.Target autoTarget() {
        AutoReadController auto = ReflectionHelpers.getField(activity, "autoRead");
        assertNotNull(auto);
        return ReflectionHelpers.getField(auto, "target");
    }

    private void finishShortBook(ReadingView reader, ScrollChapters scroll) throws InterruptedException {
        AutoReadController.Target target = autoTarget();
        for (int chapter = 2; chapter < 7; chapter++) {
            int loaded = chapter;
            awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(loaded) != null);
            target.advance(scroll.getHeight(), 0);
            assertEquals(chapter - 1, reader.navigationChapter());
        }
        int y = scroll.getScrollY();
        awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(7) != null);
        assertEquals(y, scroll.getScrollY());
        assertTrue(reader.findViewWithTag(7).getBottom() < scroll.getHeight());
        assertFalse(target.advance(1, 0));
        awaitReader(() -> scroll.ready() && reader.autoReadHeight() == 0);
        assertEquals(y, scroll.getScrollY());
        assertEquals(5, reader.visiblePosition().chapter);
        assertNotNull(label("100.0%"));
    }

    // Keep all eight short chapters and their headings inside one viewport.
    @Config(qualifiers = "w412dp-h1100dp-mdpi")
    @Test public void shortOnlineCompletionSurvivesShelfAndReopening() throws Exception {
        Book book = openShortAutoReader(ReadingSettings.Flip.SCROLL);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        finishShortBook(reader, (ScrollChapters) view(ScrollChapters.class::isInstance));
        assertEndSurvivesReopening(book);
    }

    @Test public void frameDrivenAutoReadFinishesAndReopensAtEnd() throws Exception {
        Book book = openShortReader(ReadingSettings.Flip.SCROLL);
        startAutoRead(false);
        awaitReader(() -> ReflectionHelpers.getField(activity, "autoRead") == null
                && label("100.0%") != null);
        assertEndSurvivesReopening(book);
    }

    private void assertEndSurvivesReopening(Book book) throws Exception {
        Library library = new Library(activity);
        int end = book.readLocalText(7).length();
        shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS);
        assertEquals(7, library.chapter(book.id));
        assertEquals(end, library.offset(book.id));
        activity.onBackPressed();
        idle();
        assertEquals("已读 100.0%", library.progressLabel(book.id));
        assertEquals(7, library.chapter(book.id));
        assertEquals(end, library.offset(book.id));
        chooseFirst((ListView) view(ListView.class::isInstance));
        awaitReader(() -> label("第八章 出港") != null && readerContains("第八章正文") && label("100.0%") != null);
        ReadingView reopened = (ReadingView) view(ReadingView.class::isInstance);
        awaitReader(() -> reopened.visiblePosition() != null);
        reopened.flushPosition();
        assertEquals(7, library.chapter(book.id));
        assertEquals(end, library.offset(book.id));
        for (int i = 1; i <= 8; i++) assertEquals(1, requestCount("GET /chapter/" + i));
    }

    @Config(qualifiers = "w412dp-h1100dp-mdpi")
    @Test public void shortOnlineCompletionReleasesSavedEndWhenReadingBack() throws Exception {
        Book book = openShortAutoReader(ReadingSettings.Flip.SCROLL);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        ScrollChapters scroll = (ScrollChapters) view(ScrollChapters.class::isInstance);
        finishShortBook(reader, scroll);
        scroll.scrollTo(0, 0);
        awaitReader(() -> scroll.ready() && scroll.getChildAt(0).getPaddingBottom() == 0);
        assertEquals(0, reader.visiblePosition().chapter);
        assertNull(label("100.0%"));
        activity.onBackPressed();
        idle();
        Library library = new Library(activity);
        assertEquals(0, library.chapter(book.id));
        assertEquals(0, library.offset(book.id));
        assertEquals("已读 0.0%", library.progressLabel(book.id));
    }

    private ActionSheet awaitReadError() throws InterruptedException {
        awaitReader(() -> ShadowDialog.getLatestDialog() instanceof ActionSheet
                && ShadowDialog.getLatestDialog().isShowing()
                && "重试当前书源".contentEquals(((ActionSheet) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_NEUTRAL).getText()));
        return (ActionSheet) ShadowDialog.getLatestDialog();
    }

    private void awaitPrefetchFailure(ReadingView reader, int chapter) throws InterruptedException {
        ScrollChapters scroll = ReflectionHelpers.getField(reader, "scroll");
        awaitReader(() -> scroll.boundaryFailure(chapter) != null);
        assertEquals(1, requestCount("GET /chapter/" + (chapter + 1)));
    }

    private void drainPrefetch(ReadingView reader) throws Exception {
        ScrollChapters scroll = ReflectionHelpers.getField(reader, "scroll");
        ExecutorService loader = ReflectionHelpers.getField(scroll, "loader");
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS);
        loader.submit(() -> {}).get(5, TimeUnit.SECONDS);
        idle();
    }

    @Test public void coverPrefetchFailureSurvivesSourceRecoveryUntilExplicitRetry() throws Exception {
        unavailableChapters.add(2);
        openShortReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        awaitPrefetchFailure(reader, 1);
        unavailableChapters.remove(2);
        startAutoRead(true);
        awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(0) != null);
        drainPrefetch(reader);
        assertEquals(1, requestCount("GET /chapter/2"));
        assertFalse(autoTarget().advance(reader.autoReadHeight(), 0));
        ActionSheet error = awaitReadError();
        assertEquals(0, reader.navigationChapter());
        assertEquals(1, requestCount("GET /chapter/2"));
        error.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> reader.navigationChapter() == 1 && readerContains("第二章正文"));
        assertEquals(2, requestCount("GET /chapter/2"));
    }

    private Book downloadAfterSecondChapterFailure(ReadingSettings.Flip flip, boolean hold) throws Exception {
        unavailableChapters.add(2);
        Book book = openShortReader(flip, "test-download-recovery-" + flip.name());
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        awaitPrefetchFailure(reader, 1);
        drainPrefetch(reader);
        unavailableChapters.remove(2);
        holdSecondChapter = hold;
        openReadingMenu();
        click("下载");
        ActionSheet sheet = (ActionSheet) ShadowDialog.getLatestDialog();
        sheet.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> requestCount("GET /chapter/2") == 2);
        click("收起阅读菜单");
        return book;
    }

    private boolean downloadFinished(Book book) {
        BookRangeDownload.Snapshot state = BookRangeDownload.snapshot(book.id);
        return state != null && !state.running && state.error == null
                && state.finished == book.chapterCount() && state.total == book.chapterCount();
    }

    private void assertDownloadedWindow(Book book, ReadingView reader) throws Exception {
        awaitReader(() -> downloadFinished(book)
                && reader.autoReadHeight() > 0 && reader.findViewWithTag(2) != null);
        for (int i = 0; i < 8; i++) assertTrue(Book.chapterFile(book.directory(), i).isFile());
        assertTrue(readerContains("第二章正文"));
        assertTrue(readerContains("第三章正文"));
        assertEquals(0, reader.navigationChapter());
        ScrollChapters scroll = (ScrollChapters) view(ScrollChapters.class::isInstance);
        assertNull(scroll.boundaryFailure(1));
        autoTarget().advance(scroll.getHeight(), 0);
        assertEquals(1, reader.navigationChapter());
        awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(3) != null);
        autoTarget().advance(scroll.getHeight(), 0);
        assertEquals(2, reader.navigationChapter());
        assertEquals(2, requestCount("GET /chapter/2"));
        assertEquals(1, requestCount("GET /chapter/3"));
    }

    @Test public void downloadRepairsFailedCoverPrefetchBeforeStartingAutoRead() throws Exception {
        Book book = downloadAfterSecondChapterFailure(ReadingSettings.Flip.COVER, false);
        awaitReader(() -> downloadFinished(book));
        assertTrue(book.readLocalText(1).contains("第二章正文"));
        assertDownloadedWindow(book, startAutoRead(true));
    }

    @Test public void downloadFillsGapInActiveScrollWindowAfterThirdChapterWasDiscarded() throws Exception {
        Book book = downloadAfterSecondChapterFailure(ReadingSettings.Flip.SCROLL, true);
        ReadingView reader = startAutoRead(true);
        assertNull(reader.findViewWithTag(2));
        allowChapterContinuation.countDown();
        assertDownloadedWindow(book, reader);
    }

    @Test public void coverPrefetchChecksCachedFileWithoutOpeningItsBody() throws Exception {
        Book book = openShortReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        drainPrefetch(reader);
        File third = new File(activity.getCacheDir(), "online-chapters/" + book.id + "/2.txt");
        assertTrue(third.isFile());
        assertTrue(third.setReadable(false, false));
        try {
            if (!third.canRead()) assertThrows(IOException.class, () -> book.readChapter(2));
            assertNull(OnlineBookStore.prefetch(activity, book, 2));
            reader.goToChapter(1);
            awaitReader(() -> reader.navigationChapter() == 1 && readerContains("第二章正文"));
            drainPrefetch(reader);
            ScrollChapters scroll = ReflectionHelpers.getField(reader, "scroll");
            assertNull(scroll.boundaryFailure(2));
            assertFalse(readerContains("第三章正文"));
        } finally {
            assertTrue(third.setReadable(true, true));
        }
        reader.goToChapter(2);
        awaitReader(() -> reader.navigationChapter() == 2 && readerContains("第三章正文"));
        assertEquals(1, requestCount("GET /chapter/3"));
    }

    @Test public void foregroundTakesCachedPrefetchWhileNextRequestBlocksTheLoader() throws Exception {
        openShortReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        drainPrefetch(reader);
        ScrollChapters scroll = ReflectionHelpers.getField(reader, "scroll");
        ExecutorService loader = ReflectionHelpers.getField(scroll, "loader");
        scroll.startOnlineWindow(0, false);
        // Keep the cache-hit callback queued and occupy the worker with the next request.
        CountDownLatch busy = new CountDownLatch(1);
        loader.submit(() -> {
            busy.countDown();
            return allowChapterContinuation.await(15, TimeUnit.SECONDS);
        });
        assertTrue(busy.await(5, TimeUnit.SECONDS));
        reader.goToChapter(1);
        awaitReader(() -> reader.navigationChapter() == 1 && readerContains("第二章正文"));
        allowChapterContinuation.countDown();
        assertEquals(1, requestCount("GET /chapter/2"));
    }

    @Test public void switchingToScrollTakesPendingCachedAndNetworkPrefetchesInOrder() throws Exception {
        holdFourthChapter = true;
        openShortReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        drainPrefetch(reader);
        ScrollChapters scroll = ReflectionHelpers.getField(reader, "scroll");
        ExecutorService loader = ReflectionHelpers.getField(scroll, "loader");
        CountDownLatch startPrefetch = new CountDownLatch(1);
        loader.submit(() -> startPrefetch.await(10, TimeUnit.SECONDS));
        reader.goToChapter(1);
        awaitReader(() -> reader.navigationChapter() == 1 && readerContains("第二章正文"));
        scroll.startOnlineWindow(1, false);
        startPrefetch.countDown();
        // The third chapter's cache-hit callback is queued before the fourth request starts.
        assertTrue(fourthChapterRequested.await(5, TimeUnit.SECONDS));
        reader.applyStyle(Color.WHITE, Color.BLACK, android.graphics.Typeface.DEFAULT, 20, 16, 1.35f,
                ReadingSettings.Flip.SCROLL, false);
        scroll.startOnlineWindow(1, true);
        awaitReader(() -> scroll.ready() && readerContains("第三章正文"));
        assertNull(reader.findViewWithTag(3));
        allowChapterContinuation.countDown();
        awaitReader(() -> scroll.ready() && reader.findViewWithTag(3) != null);
        assertTrue(readerContains("第三章正文"));
        assertTrue(readerContains("第四章正文"));
        assertEquals(1, requestCount("GET /chapter/3"));
        assertEquals(1, requestCount("GET /chapter/4"));
    }

    private Book openAutoReadWithFourthChapterHeld() throws Exception {
        holdFourthChapter = true;
        Book book = openShortReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        drainPrefetch(reader);
        reader.goToChapter(1);
        awaitReader(() -> requestCount("GET /chapter/4") == 1);
        startAutoRead(true);
        awaitReader(() -> reader.autoReadHeight() > 0 && readerContains("第三章正文"));
        assertNull(reader.findViewWithTag(3));
        click("自动阅读");
        click("退出自动阅读");
        shadowOf(Looper.getMainLooper()).idleFor(128, TimeUnit.MILLISECONDS);
        assertNull(view(ScrollChapters.class::isInstance));
        assertEquals(1, reader.navigationChapter());
        ScrollChapters scroll = ReflectionHelpers.getField(reader, "scroll");
        Map<?, ?> pending = ReflectionHelpers.getField(scroll, "pending");
        assertTrue(pending.containsKey(2));
        return book;
    }

    private void releaseFourthChapterAndCheckRequests(Book book) {
        allowChapterContinuation.countDown();
        awaitReader(() -> OnlineBookStore.isChapterAvailable(activity, book, 3));
        assertEquals(1, requestCount("GET /chapter/3"));
        assertEquals(1, requestCount("GET /chapter/4"));
    }

    @Test public void menuAutoReadShowsCachedThirdChapterWhileFourthIsStillDownloading() throws Exception {
        Book book = openAutoReadWithFourthChapterHeld();
        ReadingView reader = startAutoRead(true);
        awaitReader(() -> reader.autoReadHeight() > 0 && readerContains("第三章正文"));
        assertNull(reader.findViewWithTag(3));
        releaseFourthChapterAndCheckRequests(book);
        awaitReader(() -> reader.autoReadHeight() > 0 && readerContains("第四章正文"));
    }

    @Test public void directoryTakesQueuedCachedChapterWhileFourthIsStillDownloading() throws Exception {
        Book book = openAutoReadWithFourthChapterHeld();
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        openReadingMenu();
        click("目录");
        ListView directory = (ListView) view(ListView.class::isInstance);
        directory.performItemClick(directory.getAdapter().getView(2, null, directory), 2,
                directory.getItemIdAtPosition(2));
        awaitReader(() -> reader.navigationChapter() == 2 && readerContains("第三章正文"));
        releaseFourthChapterAndCheckRequests(book);
    }

    @Test public void retryingFourthChapterKeepsFifthFailureAfterReturningToCover() throws Exception {
        longThirdChapter = true;
        unavailableChapters.addAll(Arrays.asList(4, 5));
        openShortReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        startAutoRead(true);
        reader.goToChapter(2);
        awaitReader(() -> reader.autoReadHeight() > 0 && readerContains("第三章正文"));
        awaitPrefetchFailure(reader, 3);
        awaitPrefetchFailure(reader, 4);
        ScrollChapters scroll = (ScrollChapters) view(ScrollChapters.class::isInstance);
        assertTrue(scroll.getChildAt(0).getHeight() > scroll.getHeight());
        unavailableChapters.clear();
        assertTrue(autoTarget().advance(scroll.getHeight(), 0));
        assertEquals(2, reader.navigationChapter());
        assertFalse(autoTarget().advance(scroll.getChildAt(0).getHeight(), 0));
        ActionSheet error = awaitReadError();
        awaitReader(() -> reader.visiblePosition() != null && reader.visiblePosition().offset > 0);
        assertNull(view(ScrollChapters.class::isInstance));
        assertEquals(2, reader.navigationChapter());
        drainPrefetch(reader);
        assertEquals(1, requestCount("GET /chapter/4"));
        assertEquals(1, requestCount("GET /chapter/5"));
        error.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> reader.navigationChapter() == 3 && readerContains("第四章正文")
                && requestCount("GET /chapter/6") == 1);
        drainPrefetch(reader);
        assertEquals(2, requestCount("GET /chapter/4"));
        assertEquals(1, requestCount("GET /chapter/5"));
        assertNull(scroll.boundaryFailure(3));
        assertNotNull(scroll.boundaryFailure(4));
    }

    @Test public void frameDrivenAutoReadStopsAtFailedNeighborUntilRetry() throws Exception {
        unavailableChapters.add(2);
        openShortReader(ReadingSettings.Flip.SCROLL);
        ReadingView reader = startAutoRead(false);
        ActionSheet error = awaitReadError();
        assertNull(ReflectionHelpers.getField(activity, "autoRead"));
        assertEquals(0, reader.navigationChapter());
        assertEquals(1, requestCount("GET /chapter/2"));
        unavailableChapters.remove(2);
        error.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> reader.navigationChapter() == 1 && readerContains("第二章正文"));
        assertEquals(2, requestCount("GET /chapter/2"));
    }

    @Test public void failedNextChapterWaitsForExplicitRetryBeforeOpening() throws Exception {
        unavailableChapters.add(2);
        openShortAutoReader(ReadingSettings.Flip.SCROLL);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        ScrollChapters scroll = (ScrollChapters) view(ScrollChapters.class::isInstance);
        awaitPrefetchFailure(reader, 1);
        assertEquals(0, reader.navigationChapter());
        assertFalse(autoTarget().advance(scroll.getHeight(), 0));
        ActionSheet error = awaitReadError();
        assertEquals(0, reader.autoReadHeight());
        assertEquals(0, scroll.getScrollY());
        assertTrue(readerContains("第一章正文"));
        assertEquals(1, requestCount("GET /chapter/2"));
        unavailableChapters.remove(2);
        error.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> reader.navigationChapter() == 1 && readerContains("第二章正文"));
        assertEquals(2, requestCount("GET /chapter/2"));
        assertEquals(0, reader.autoReadHeight());
    }

    @Test public void manualAutoPageStopsAtSecondFailedNeighborWithoutSkippingLoadedText() throws Exception {
        unavailableChapters.add(3);
        openShortAutoReader(ReadingSettings.Flip.SCROLL);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        awaitPrefetchFailure(reader, 2);
        assertTrue(readerContains("第二章正文"));
        assertEquals(0, reader.navigationChapter());
        assertTrue(reader.turnPage(1));
        ActionSheet error = awaitReadError();
        assertEquals(0, reader.navigationChapter());
        assertTrue(readerContains("第一章正文"));
        assertTrue(readerContains("第二章正文"));
        assertEquals(1, requestCount("GET /chapter/3"));
        assertEquals(0, requestCount("GET /chapter/4"));
        error.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> requestCount("GET /chapter/3") == 2);
        assertNotSame(error, awaitReadError());
        assertEquals(0, reader.navigationChapter());
        assertTrue(readerContains("第一章正文"));
        assertEquals(2, requestCount("GET /chapter/3"));
    }

    @Test public void pendingThenFailedNeighborDoesNotRestartPrefetchWhenRestoringPages() throws Exception {
        holdFourthChapter = true;
        unavailableChapters.add(4);
        openShortAutoReader(ReadingSettings.Flip.COVER);
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(2) != null);
        AutoReadController.Target target = autoTarget();
        target.advance(reader.autoReadHeight(), 0);
        awaitReader(() -> requestCount("GET /chapter/4") == 1 && reader.autoReadHeight() > 0);
        assertFalse(target.advance(1, 0));
        assertEquals(1, reader.navigationChapter());
        assertEquals(0, requestCount("GET /chapter/5"));
        assertNotNull(ReflectionHelpers.getField(activity, "autoRead"));
        allowChapterContinuation.countDown();
        awaitPrefetchFailure(reader, 3);
        assertFalse(target.advance(1, 0));
        ActionSheet error = awaitReadError();
        awaitReader(() -> reader.visiblePosition() != null && readerContains("第二章正文"));
        assertNull(view(ScrollChapters.class::isInstance));
        drainPrefetch(reader);
        assertEquals(1, requestCount("GET /chapter/4"));
        error.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        awaitReader(() -> requestCount("GET /chapter/4") == 2);
        assertNotSame(error, awaitReadError());
        assertEquals(1, reader.navigationChapter());
        assertTrue(readerContains("第二章正文"));
        assertEquals(2, requestCount("GET /chapter/4"));
        assertEquals(0, requestCount("GET /chapter/5"));
    }

    @Test public void autoReadWaitsAtShortChapterBoundaryWithoutMovingBackOrPrefetchingFurther() throws Exception {
        eightChapterFixture = true;
        holdFourthChapter = true;
        Context app = RuntimeEnvironment.getApplication();
        Book book = prepareListeningBook(app);
        new Library(app).opened(book);
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        awaitReader(() -> label("第一章 出港") != null && requestCount("GET /chapter/3") == 1);
        ReadingView reader = startAutoRead(true);
        awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(2) != null);
        ScrollChapters scroll = (ScrollChapters) view(ScrollChapters.class::isInstance);
        assertEquals(0, requestCount("GET /chapter/4"));
        reader.advanceAutoRead(scroll.getHeight(), 0);
        awaitReader(() -> requestCount("GET /chapter/4") == 1 && reader.autoReadHeight() > 0);
        assertEquals(1, reader.navigationChapter());
        int boundary = scroll.getScrollY();
        assertTrue(boundary > 0);
        assertFalse(reader.advanceAutoRead(1, 0));
        assertEquals(boundary, scroll.getScrollY());
        assertEquals(0, requestCount("GET /chapter/5"));
        assertEquals(1, requestCount("GET /chapter/4"));
        allowChapterContinuation.countDown();
        awaitReader(() -> reader.autoReadHeight() > 0 && reader.findViewWithTag(3) != null);
        assertEquals(boundary, scroll.getScrollY());
        reader.advanceAutoRead(scroll.getHeight(), 0);
        assertEquals(2, reader.navigationChapter());
        awaitReader(() -> requestCount("GET /chapter/5") == 1);
        assertEquals(0, requestCount("GET /chapter/6"));
    }

    @Test public void fullPlayerOnlyAddsAnOnlineBookOnExplicitShelfAction() throws Exception {
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        Book book = prepareListeningBook(app);
        Files.write(Book.chapterFile(book.directory(), 0).toPath(), "本地正文。".getBytes(StandardCharsets.UTF_8));
        android.content.Intent intent = new android.content.Intent(app, MainActivity.class)
                .putExtra(ReadAloudService.EXTRA_OPEN_LISTEN_BOOK, book.id);
        controller = Robolectric.buildActivity(MainActivity.class, intent).setup();
        activity = controller.get();
        await(() -> label("加书架") != null);
        Library library = new Library(activity);
        assertFalse(library.onShelf(book.id));
        click("加书架");
        assertTrue(library.onShelf(book.id));
        assertNotNull(label("去书架"));
        assertNotNull(label("收起听书面板"));
        click("去书架");
        await(() -> view(ShelfView.class::isInstance) != null);
        assertEquals(Collections.singletonList("GET /newbook/7/"), requests);
    }

    @Test public void readAloudUsesLocalOnlineChaptersWithoutFetchingMissingText() throws Exception {
        android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
        Book book = prepareListeningBook(context);
        File cache = new File(context.getCacheDir(), "online-chapters/" + book.id);
        Files.createDirectories(cache.toPath());
        File cached = Book.chapterFile(cache, 0);
        String text = String.join("", Collections.nCopies(4096, "木舟驶出港口。"));
        Files.write(cached.toPath(), text.getBytes(StandardCharsets.UTF_8));
        assertTrue(cached.length() > 64 * 1024);
        assertFalse(Book.chapterFile(book.directory(), 0).exists());
        try (BufferedReader reader = new BufferedReader(book.openLocalChapter(0))) {
            assertEquals(text, reader.readLine());
        }

        OnlineBookStore.downloadPersistent(context, book, 0);
        assertFalse(cached.exists());
        assertTrue(Book.chapterFile(book.directory(), 0).isFile());
        Files.write(cached.toPath(), "旧缓存".getBytes(StandardCharsets.UTF_8));
        try (BufferedReader reader = new BufferedReader(book.openLocalChapter(0))) {
            assertEquals(text, reader.readLine());
        }
        assertThrows(IOException.class, () -> book.openLocalChapter(1));
        assertEquals(Collections.singletonList("GET /newbook/7/"), requests);
        assertEquals("灯塔亮起来了。", book.readChapter(1));
        assertEquals(1, requestCount("GET /two"));
    }

    @Test public void readAloudNotificationAndRotationKeepReaderOfflineUntilDismissed() throws Exception {
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        Book book = prepareListeningBook(app);
        Files.write(Book.chapterFile(book.directory(), 0).toPath(), "本地第一章。".getBytes(StandardCharsets.UTF_8));
        android.content.Intent notification = new android.content.Intent(app, MainActivity.class)
                .putExtra(ReadAloudService.EXTRA_OPEN_LISTEN_BOOK, book.id);
        controller = Robolectric.buildActivity(MainActivity.class, notification).setup();
        activity = controller.get();
        for (ReadingSettings.Flip flip : Arrays.asList(ReadingSettings.Flip.COVER, ReadingSettings.Flip.SCROLL)) {
            if (flip == ReadingSettings.Flip.SCROLL) {
                app.getSharedPreferences("appearance", MainActivity.MODE_PRIVATE).edit()
                        .putString("flip", flip.name()).apply();
                controller.recreate();
                activity = controller.get();
            }
            await(() -> label("从当前页听") != null && label("从当前页听").isEnabled());
            assertTrue(new Library(activity).books().isEmpty());
            ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
            reader.goToOffset(1, 0);
            await(() -> reader.visiblePosition() != null);
            assertEquals(0, reader.visiblePosition().chapter);
            assertEquals(Collections.singletonList("GET /newbook/7/"), requests);
        }
        activity.onBackPressed();
        await(() -> requestCount("GET /two") == 1);
        await(() -> OnlineBookStore.isChapterAvailable(app, book, 1));
    }

    @Test public void numberedDirectoryCanShowAndReuseFirstResponseWhileLaterRangesLoad() throws Exception {
        parallelSite = Executors.newFixedThreadPool(4);
        startSite();
        android.content.Context context = org.robolectric.RuntimeEnvironment.getApplication();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/shuhaige/";
        NovelSearch.Source original = NovelSearch.loadSources(context).stream()
                .filter(source -> source.id.equals("so-2")).findFirst().get();
        JSONObject rule = new JSONObject(original.rule.toString());
        rule.getJSONObject("toc").put("nextPage", "#ranges option");
        NovelSearch.Source ranged = new NovelSearch.Source(rule, "test-range", original.name, original.ruleBaseUrl, site, true);
        NovelSearch.Hit hit = new NovelSearch.Hit(ranged, "海上来信", "林舟", site + "other/", "");
        List<String> partials = Collections.synchronizedList(new ArrayList<>());
        List<String> complete = Collections.synchronizedList(new ArrayList<>());
        NovelDownloader.Opening opening = new NovelDownloader.Opening() {
            @Override public void firstPage(String link, String chapter, String text, int offset) {
                assertEquals("第一章 出港", chapter);
                assertEquals(0, offset);
                partials.add(text);
            }
            @Override public void ready(Book book, int chapter, String text) {
                assertEquals(0, chapter);
                complete.add(text);
            }
        };
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<Book> result = reader.submit(() -> NovelDownloader.openOnline(context, hit, opening));
            await(() -> result.isDone() || requests.contains("GET /shuhaige/other/?page=2"));
            if (result.isDone()) fail("目录后页阻塞时已结束：" + result.get());
            assertEquals(1, partials.size());
            assertTrue(partials.get(0).startsWith("桅顶的蓝旗升了起来"));
            assertTrue(complete.isEmpty());
            assertEquals(1, requestCount("GET /shuhaige/parts/1"));
            assertEquals(0, requestCount("GET /shuhaige/parts/1b"));
            allowDirectoryContinuation.countDown();
            await(() -> result.isDone() || requests.contains("GET /shuhaige/parts/1b"));
            assertEquals(1, partials.size());
            allowChapterContinuation.countDown();
            Book book = result.get(12, TimeUnit.SECONDS);
            assertEquals(5, book.chapterCount());
            assertEquals(1, complete.size());
            assertTrue(complete.get(0).endsWith("岸边最后一盏灯熄灭了。"));
            assertEquals(complete.get(0), book.readChapter(0));
            assertEquals(1, requestCount("GET /shuhaige/parts/1"));
            assertEquals(1, requestCount("GET /shuhaige/parts/1b"));
        } finally {
            allowDirectoryContinuation.countDown();
            allowChapterContinuation.countDown();
            reader.shutdownNow();
        }
    }

    private int requestCount(String name) {
        synchronized (requests) { return Collections.frequency(requests, name); }
    }

    private List<String> chapterRequests() {
        List<String> result = new ArrayList<>();
        synchronized (requests) {
            for (String request : requests) if (request.startsWith("GET /chapter/")) result.add(request);
        }
        return result;
    }

    @Test public void shelfSwitchDiscoversMissingEditionsAndVerifiesOnlyTheSavedChapter() throws Exception {
        alternateSourceFixture = true;
        startSite();
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        SharedPreferences.Editor prefs = app.getSharedPreferences("novel-sources", MainActivity.MODE_PRIVATE).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(app)) {
            boolean local = source.id.equals("so-2") || source.id.equals("so-10");
            prefs.putBoolean(source.id + ".enabled", local);
            if (local) prefs.putString(source.id + ".url", source.id.equals("so-2") ? site + "shuhaige/" : site);
        }
        prefs.apply();
        NovelSearch.Source first = NovelSearch.loadSources(app).stream().filter(s -> s.id.equals("so-10")).findFirst().get();
        NovelSearch.Hit hit = new NovelSearch.Hit(first, "海上来信", "林舟", site + "book/7/", "第二章 归航");
        Book book = NovelDownloader.prepareOnlineAt(app, hit, NovelDownloader.stableBookId(hit));
        Library library = new Library(app);
        library.opened(book);
        library.savePosition(book, 1, 3, .7f);
        NovelDownloader.downloadRange(app, book, 0, 1, (done, total) -> {});
        library.saveListenBookmark(book.id, 0, 2, false);
        library.setPinned(book.id, true);
        String group = library.createGroup("在读", Collections.singleton(book.id));
        library.backToShelf();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();

        ListView choices = openShelfSources("第四章 替代");
        assertTrue(choices.getItemAtPosition(0).toString().contains("当前）\n最新章节：第二章 归航"));
        assertFalse(choices.getAdapter().isEnabled(0));
        assertTrue(choices.getItemAtPosition(1).toString().contains("最新章节：第四章 替代"));
        assertEquals(1, requestCount("GET /newbook/7/"));
        assertFalse(requests.contains("GET /shuhaige/b/2"));
        ShadowDialog.getLatestDialog().cancel();
        idle();
        assertEquals(Collections.singletonList(book.id), library.books());
        assertEquals(3, library.offset(book.id));

        choices = openShelfSources("第四章 替代");
        choices.performItemClick(choices.getAdapter().getView(1, null, choices), 1, 1);
        await(() -> !library.onShelf(book.id));
        assertEquals(1, library.books().size());
        String next = library.books().get(0);
        assertEquals(group, library.groupOf(next));
        assertTrue(library.isPinned(next));
        assertEquals(1, library.chapter(next));
        assertEquals(3, library.offset(next));
        assertEquals("", library.active());
        assertTrue(requests.contains("GET /shuhaige/b/2"));
        assertFalse(requests.contains("GET /shuhaige/b/1"));
        assertFalse(requests.contains("GET /shuhaige/b/3"));
        assertEquals(1, new OnlineSourceSwitch.Editions(Book.load(activity, next)).alternatives.size());
        assertNull(library.listenBookmark(next));

        int reads = requestCount("GET /two");
        int searches = requestCount("POST /shuhaige/search.html");
        choices = openShelfSources("第二章 归航");
        choices.performItemClick(choices.getAdapter().getView(1, null, choices), 1, 1);
        await(() -> library.onShelf(book.id));
        assertEquals(Collections.singletonList(book.id), library.books(group));
        assertEquals("离线", library.format(book.id));
        assertEquals(2, library.listenBookmark(book.id).offset);
        assertEquals(reads, requestCount("GET /two"));
        assertEquals(searches, requestCount("POST /shuhaige/search.html"));
    }

    private ListView openShelfSources(String expectedLastChapter) throws InterruptedException {
        await(() -> label("《海上来信》的更多操作") != null);
        click("《海上来信》的更多操作");
        View popup = shadowOf(activity.getApplication()).getLatestPopupWindow().getContentView();
        assertTrue(findText(popup, "换源").performClick());
        await(() -> {
            ActionSheet picker = (ActionSheet) ShadowDialog.getLatestDialog();
            ListView list = picker.getListView();
            return picker.isShowing() && list != null && list.getCount() == 2
                    && list.getItemAtPosition(1).toString().contains(expectedLastChapter);
        });
        return ((ActionSheet) ShadowDialog.getLatestDialog()).getListView();
    }

    @Test public void failedChapterKeepsCurrentTextUntilAlternateSourceChapterIsVerified() throws Exception {
        eightChapterFixture = true;
        alternateSourceFixture = true;
        unavailableChapter503 = true;
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        SharedPreferences.Editor fixture = activity.getSharedPreferences("novel-sources", MainActivity.MODE_PRIVATE).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(activity)) {
            boolean local = source.id.equals("so-2") || source.id.equals("so-10");
            fixture.putBoolean(source.id + ".enabled", local);
            if (local) fixture.putString(source.id + ".url", source.id.equals("so-2") ? site + "shuhaige/" : site);
        }
        fixture.apply();

        click("搜索书名或作者");
        ((EditText) view(EditText.class::isInstance)).setText("林舟");
        click("搜索");
        await(() -> label("找到 2 条结果") != null);
        ListView results = (ListView) view(ListView.class::isInstance);
        await(() -> findText(results, "渔村少年收到了一封...") != null);
        chooseFirst(results);
        ActionSheet details = (ActionSheet) ShadowDialog.getLatestDialog();
        View panel = details.getWindow().getDecorView();
        RadioGroup editions = (RadioGroup) find(panel, RadioGroup.class::isInstance);
        RadioButton editionA = (RadioButton) find(editions, v -> v instanceof RadioButton
                && ((RadioButton) v).getText().toString().startsWith("笔趣阁365"));
        assertNotNull(editionA);
        editions.check(editionA.getId());
        details.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        idle();
        await(() -> label("第一章 出港") != null);
        String originalBook = new Library(activity).active();
        assertTrue(new Library(activity).books().isEmpty());
        assertTrue(readerContains("第一章正文"));

        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        assertTrue(reader.performClick());
        idle();
        click("目录");
        ListView directory = (ListView) view(ListView.class::isInstance);
        directory.performItemClick(directory.getAdapter().getView(3, null, directory), 3,
                directory.getItemIdAtPosition(3));
        await(() -> ShadowDialog.getLatestDialog() != null
                && "选择书源".contentEquals(((ActionSheet) ShadowDialog.getLatestDialog())
                .getButton(DialogInterface.BUTTON_POSITIVE).getText()));
        assertEquals(1, Collections.frequency(requests, "GET /chapter/4"));
        assertEquals(originalBook, new Library(activity).active());
        assertTrue(readerContains("第一章正文"));

        ActionSheet sources = (ActionSheet) ShadowDialog.getLatestDialog();
        assertEquals("重试当前书源", sources.getButton(DialogInterface.BUTTON_NEUTRAL).getText());
        sources.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        idle();
        sources = (ActionSheet) ShadowDialog.getLatestDialog();
        ListView sourceChoices = sources.getListView();
        assertNotNull(sourceChoices);
        int shuhaige = -1;
        for (int i = 0; i < sourceChoices.getCount(); i++) {
            if (sourceChoices.getItemAtPosition(i).toString().startsWith("书海阁")) shuhaige = i;
        }
        assertTrue(shuhaige >= 0);
        sourceChoices.performItemClick(sourceChoices.getAdapter().getView(shuhaige, null, sourceChoices),
                shuhaige, sourceChoices.getItemIdAtPosition(shuhaige));

        await(() -> findText(ShadowDialog.getLatestDialog().getWindow().getDecorView(),
                "选择对应章节") != null);
        ActionSheet chapters = (ActionSheet) ShadowDialog.getLatestDialog();
        ListView chapterChoices = chapters.getListView();
        assertNotNull(chapterChoices);
        int alternateChapter = -1;
        for (int i = 0; i < chapterChoices.getCount(); i++) {
            if (chapterChoices.getItemAtPosition(i).toString().startsWith("第四章 替代")) alternateChapter = i;
        }
        assertTrue(alternateChapter >= 0);
        chapterChoices.performItemClick(chapterChoices.getAdapter().getView(alternateChapter, null, chapterChoices),
                alternateChapter, chapterChoices.getItemIdAtPosition(alternateChapter));
        await(() -> label("第四章 替代") != null);
        assertTrue(requests.contains("GET /shuhaige/b/3"));
        assertTrue(readerContains("备用书源正文验证通过"));
        assertNotEquals(originalBook, new Library(activity).active());
        assertTrue(new Library(activity).books().isEmpty());
        assertEquals("海上来信", Book.load(activity, new Library(activity).active()).title);
    }

    private boolean readerContains(String text) {
        ReadingView reader = (ReadingView) view(ReadingView.class::isInstance);
        if (reader == null) return false;
        return readerContains(reader, text);
    }

    private static boolean readerContains(View view, String text) {
        if (view.getVisibility() != View.VISIBLE) return false;
        if (view instanceof ReaderPages) {
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            CharSequence rendered = info.getText();
            info.recycle();
            return rendered != null && rendered.toString().contains(text);
        }
        if (view instanceof TextView) return ((TextView) view).getText().toString().contains(text);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (readerContains(group.getChildAt(i), text)) return true;
            }
        }
        return false;
    }

    @Test public void failedFirstChapterLetsUserCancelSourceChoiceBeforeOpeningAlternate() throws Exception {
        eightChapterFixture = true;
        alternateSourceFixture = true;
        firstChapterFailureFixture = true;
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        SharedPreferences.Editor fixture = activity.getSharedPreferences("novel-sources", MainActivity.MODE_PRIVATE).edit();
        for (NovelSearch.Source source : NovelSearch.loadSources(activity)) {
            boolean local = source.id.equals("so-2") || source.id.equals("so-10");
            fixture.putBoolean(source.id + ".enabled", local);
            if (local) fixture.putString(source.id + ".url", source.id.equals("so-2") ? site + "shuhaige/" : site);
        }
        fixture.apply();

        click("搜索书名或作者");
        ((EditText) view(EditText.class::isInstance)).setText("林舟");
        click("搜索");
        await(() -> label("找到 2 条结果") != null);
        ListView results = (ListView) view(ListView.class::isInstance);
        await(() -> findText(results, "渔村少年收到了一封...") != null);
        chooseFirst(results);
        ActionSheet details = (ActionSheet) ShadowDialog.getLatestDialog();
        View panel = details.getWindow().getDecorView();
        RadioGroup editions = (RadioGroup) find(panel, RadioGroup.class::isInstance);
        RadioButton original = (RadioButton) find(editions, v -> v instanceof RadioButton
                && ((RadioButton) v).getText().toString().startsWith("笔趣阁365"));
        assertNotNull(original);
        editions.check(original.getId());
        int firstChapterRequestsBefore = Collections.frequency(requests, "GET /chapter/1");
        details.getButton(DialogInterface.BUTTON_POSITIVE).performClick();

        await(() -> label("重试当前书源") != null && label("选择其他书源") != null);
        assertTrue(requests.contains("GET /newbook/7/"));
        assertTrue("当前选中源应开始读取正文", Collections.frequency(requests, "GET /chapter/1")
                >= firstChapterRequestsBefore + 1);
        assertFalse(requests.contains("GET /shuhaige/b/1"));
        assertTrue(new Library(activity).books().isEmpty());
        assertEquals("", new Library(activity).active());

        int beforeRetry = Collections.frequency(requests, "GET /chapter/1");
        click("重试当前书源");
        await(() -> Collections.frequency(requests, "GET /chapter/1") > beforeRetry
                && label("选择其他书源") != null);
        assertFalse(requests.contains("GET /shuhaige/b/1"));
        assertTrue(new Library(activity).books().isEmpty());

        click("选择其他书源");
        ActionSheet choices = (ActionSheet) ShadowDialog.getLatestDialog();
        ListView sourceChoices = choices.getListView();
        assertNotNull(sourceChoices);
        assertTrue(sourceChoices.getCount() >= 1);
        assertFalse(requests.contains("GET /shuhaige/b/1"));
        int alternateTocReads = Collections.frequency(requests, "GET /shuhaige/other/");
        choices.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        await(() -> label("重试当前书源") != null);
        assertEquals(alternateTocReads, Collections.frequency(requests, "GET /shuhaige/other/"));
        assertFalse(requests.contains("GET /shuhaige/b/1"));
        assertTrue(new Library(activity).books().isEmpty());
        assertEquals("", new Library(activity).active());

        click("选择其他书源");
        choices = (ActionSheet) ShadowDialog.getLatestDialog();
        sourceChoices = choices.getListView();
        int alternate = -1;
        for (int i = 0; i < sourceChoices.getCount(); i++) {
            if (sourceChoices.getItemAtPosition(i).toString().startsWith("书海阁")) alternate = i;
        }
        assertTrue(alternate >= 0);
        sourceChoices.performItemClick(sourceChoices.getAdapter().getView(alternate, null, sourceChoices),
                alternate, sourceChoices.getItemIdAtPosition(alternate));
        await(() -> requests.contains("GET /shuhaige/other/")
                && requests.contains("GET /shuhaige/b/1")
                && label("第一章 出港") != null);
        Library shelf = new Library(activity);
        assertTrue(shelf.books().isEmpty());
        Book opened = Book.load(activity, shelf.active());
        assertEquals("海上来信", opened.title);
        assertTrue(opened.readChapter(0).contains("书海阁第1章正文"));
    }

    @Test public void configuredCoverLoadsOverHttpsAndLateImageDoesNotReplaceRecycledRow() throws Exception {
        Bitmap blue = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888);
        blue.eraseColor(Color.BLUE);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        assertTrue(blue.compress(Bitmap.CompressFormat.PNG, 100, png));
        coverPng = png.toByteArray();
        startSite();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        JSONObject search = new JSONObject().put("result", "article").put("bookName", "a")
                .put("coverUrl", ".painting@data-src");
        NovelSearch.Source source = new NovelSearch.Source(new JSONObject().put("url", site)
                .put("search", search), "covers", site, true);
        String html = "<article><a href='/one'>海风</a><span class='painting' data-src='/cover.png'></span>"
                + "<p class=intro>风从海上来。</p></article>"
                + "<article><a href='/two'>海湾</a><p class=intro>航船驶入港湾。</p></article>";
        NovelSearch.Report report = new NovelSearch.Report();
        report.hits.addAll(new NovelSearch().parse(source, Jsoup.parse(html, site), "海"));
        assertEquals(2, report.hits.size());
        assertEquals(site + "cover.png", report.hits.get(0).coverUrl);
        assertEquals("", report.hits.get(1).coverUrl);

        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        OnlineResultsView results = new OnlineResultsView(activity, new ReadingSettings(activity), (hit, editions) -> {});
        results.display("海", report, "");
        ListView list = (ListView) find(results, ListView.class::isInstance);
        View row = list.getAdapter().getView(0, null, list);
        activity.setContentView(row);
        ShelfCover cover = (ShelfCover) find(row, ShelfCover.class::isInstance);
        cover.layout(0, 0, 66, 88);
        await(() -> requests.contains("GET /cover.png"));
        assertSame(row, list.getAdapter().getView(1, row, list));
        assertNotNull(findText(row, "海湾"));
        Bitmap frame = Bitmap.createBitmap(66, 88, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(frame);
        cover.draw(canvas);
        int fallback = frame.getPixel(33, 73);
        assertEquals(255, Color.alpha(fallback));
        assertNotEquals(Color.BLUE, fallback);

        // Drain the in-flight decoder and its UI callback before checking the recycled row.
        ThreadPoolExecutor loader = ReflectionHelpers.getStaticField(ShelfCover.class, "ONLINE_LOADER");
        allowCover.countDown();
        await(() -> loader.getActiveCount() == 0 && loader.getQueue().isEmpty());
        idle();
        cover.draw(canvas);
        assertEquals(fallback, frame.getPixel(33, 73));
        assertSame(row, list.getAdapter().getView(0, row, list));
        cover.draw(canvas);
        assertEquals(Color.BLUE, frame.getPixel(33, 73));
        assertEquals(Collections.singletonList("GET /cover.png"), requests);
    }

    @Test public void firstHundredGroupedResultsFetchIntrosBeforeScrollingAndTheNextLoadsOnDemand() throws Exception {
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        List<NovelSearch.Source> sources = NovelSearch.loadSources(activity);
        NovelSearch.Source source = sources.stream()
                .filter(s -> s.id.equals("so-10")).findFirst().get().withBaseUrl(site, true);
        NovelSearch.Source alternative = sources.stream()
                .filter(s -> s.id.equals("so-2")).findFirst().get().withBaseUrl(site, true);
        NovelSearch.Report report = new NovelSearch.Report();
        report.hits.add(new NovelSearch.Hit(source, "海风", "林舟", site + "unused-edition/", ""));
        report.hits.add(new NovelSearch.Hit(alternative, "海风", "林舟", site + "inline/", "第九章 潮起", "风从海上来。"));
        List<Integer> missingNumbers = Arrays.asList(17, 35, 62, 98);
        List<NovelSearch.Hit> offscreenBooks = new ArrayList<>();
        List<String> expectedRequests = new ArrayList<>(Arrays.asList("GET /book/7/", "GET /shuhaige/other/"));
        for (int number = 2; number < 100; number++) {
            String path = "prefetch/" + number + "/";
            boolean lacksIntro = missingNumbers.contains(number);
            NovelSearch.Hit hit = new NovelSearch.Hit(source, "海风" + number, "林舟",
                    site + path, "", lacksIntro ? "" : "结果自带简介");
            report.hits.add(hit);
            if (lacksIntro) {
                offscreenBooks.add(hit);
                expectedRequests.add("GET /" + path);
            }
        }
        NovelSearch.Hit missing = new NovelSearch.Hit(source, "海上来信", "林舟", site + "book/7/", "");
        NovelSearch.Hit complete = new NovelSearch.Hit(alternative, "海上来信", "林舟", site + "shuhaige/other/", "");
        NovelSearch.Hit last = new NovelSearch.Hit(source, "海峡", "林舟", site + "slow-intro/", "");
        report.hits.addAll(Arrays.asList(missing, complete, last));

        OnlineResultsView results = new OnlineResultsView(activity, new ReadingSettings(activity), (hit, editions) -> {});
        results.display("海", report, "");
        ListView list = showOneRow(results);
        ResultIntroLoader intros = ReflectionHelpers.getField(results, "intros");
        await(() -> intros.known(complete) != null
                && offscreenBooks.stream().allMatch(hit -> intros.known(hit) != null));
        assertEquals(101, list.getCount());
        assertEquals(0, list.getFirstVisiblePosition());
        assertEquals(1, list.getChildCount());
        assertNotNull(findText(list, "最新章节：第九章 潮起"));
        assertFalse(requests.contains("GET /inline/"));
        assertEquals("", intros.known(missing));
        for (NovelSearch.Hit hit : offscreenBooks) assertEquals(hit.title + "的简介", intros.known(hit));
        assertNull(intros.known(last));
        assertRequestedOnceInAnyOrder(expectedRequests);

        results.display("海", report, "搜索完成");
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS);
        list.setSelectionFromTop(100, 0);
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS);
        assertEquals(100, list.getFirstVisiblePosition());
        assertNotNull(findText(list, "海峡"));
        await(() -> requests.contains("GET /slow-intro/"));
        list.setSelection(99);
        await(() -> findText(list, "渔村少年收到了一封来自远海的信。") != null);
        allowIntro.countDown();
        await(() -> !intros.isLoading(last));
        assertNull(findText(list, "旧书的迟到简介"));
        expectedRequests.add("GET /slow-intro/");
        await(() -> findText(list, "最新章节：第二章 归航") != null);
        expectedRequests.add("GET /newbook/7/");
        assertRequestedOnceInAnyOrder(expectedRequests);

        list.performItemClick(list.getChildAt(0), 99, list.getItemIdAtPosition(99));
        ActionSheet sheet = (ActionSheet) ShadowDialog.getLatestDialog();
        View panel = sheet.getWindow().getDecorView();
        RadioGroup editions = (RadioGroup) find(panel, RadioGroup.class::isInstance);
        assertEquals(2, editions.getChildCount());
        RadioButton second = (RadioButton) editions.getChildAt(1);
        assertTrue(second.getText().toString().startsWith(alternative.name));
        editions.check(second.getId());
        idle();
        assertNotNull(findText(panel, "渔村少年收到了一封来自远海的信。"));
        assertEquals(1, Collections.frequency(requests, "GET /shuhaige/other/"));
    }

    @Test public void changingQueryStopsAPendingPrefetchFromTryingAnOldAlternateEdition() throws Exception {
        startSite();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        String site = "https://127.0.0.1:" + server.getLocalPort() + "/";
        List<NovelSearch.Source> sources = NovelSearch.loadSources(activity);
        NovelSearch.Source source = sources.get(0).withBaseUrl(site, true);
        NovelSearch.Source alternate = sources.get(1).withBaseUrl(site, true);
        NovelSearch.Report old = new NovelSearch.Report();
        old.hits.add(new NovelSearch.Hit(source, "旧甲", "林舟", site + "inline/", "第十章", "旧甲简介"));
        NovelSearch.Hit pending = new NovelSearch.Hit(source, "旧乙", "林舟", site + "slow-empty/", "");
        NovelSearch.Hit fallback = new NovelSearch.Hit(alternate, "旧乙", "林舟", site + "old-fallback/", "");
        old.hits.addAll(Arrays.asList(pending, fallback));
        OnlineResultsView results = new OnlineResultsView(activity, new ReadingSettings(activity), (hit, editions) -> {});
        results.display("旧", old, "");
        ListView list = showOneRow(results);
        await(() -> requests.contains("GET /slow-empty/"));

        NovelSearch.Report current = new NovelSearch.Report();
        current.hits.add(new NovelSearch.Hit(source, "新书", "林舟", site + "shuhaige/other/", ""));
        results.beginSearch();
        results.display("新", current, "");
        await(() -> findText(list, "新书") != null);
        allowIntro.countDown();
        await(() -> findText(list, "渔村少年收到了一封来自远海的信。") != null);
        ResultIntroLoader intros = ReflectionHelpers.getField(results, "intros");
        await(() -> !intros.isLoading(pending) && !intros.isLoading(fallback));
        assertEquals(Arrays.asList("GET /slow-empty/", "GET /shuhaige/other/"), requests);
    }

    private ListView showOneRow(OnlineResultsView results) {
        FrameLayout frame = new FrameLayout(activity);
        frame.addView(results, FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(activity, 110));
        activity.setContentView(frame);
        return (ListView) find(results, ListView.class::isInstance);
    }

    private void assertRequestedOnceInAnyOrder(List<String> expected) {
        assertEquals(requests.toString(), expected.size(), requests.size());
        for (String path : expected) assertEquals(path, 1, Collections.frequency(requests, path));
    }

    private void startSite() throws Exception {
        File keys = new File(temporary.getRoot(), "site.p12");
        String password = "test-only";
        // Generate a fresh localhost identity for this test. The client trusts only that certificate.
        String keytool = new File(System.getProperty("java.home"), "bin/keytool").getPath();
        Process generate = new ProcessBuilder(keytool, "-genkeypair", "-alias", "site", "-keystore",
                keys.getPath(), "-storetype", "PKCS12", "-storepass", password, "-keypass", password,
                "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=localhost", "-ext",
                "SAN=ip:127.0.0.1", "-validity", "2").redirectErrorStream(true).start();
        String result = read(generate.getInputStream());
        assertEquals(result, 0, generate.waitFor());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keys)) { store.load(in, password.toCharArray()); }
        KeyManagerFactory key = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        key.init(store, password.toCharArray());
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(key.getKeyManagers(), trust.getTrustManagers(), null);
        server = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        siteThread = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    if (parallelSite == null) serve(socket);
                    else parallelSite.execute(() -> serve(socket));
                } catch (IOException error) {
                    if (!server.isClosed()) serverError = error;
                    return;
                }
            }
        }, "novel-fixture-site");
        siteThread.start();
        previousFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
    }

    private void serve(Socket connection) {
        try (Socket socket = connection) {
            socket.setSoTimeout(10000);
            respond(socket);
        } catch (IOException error) {
            if (!server.isClosed()) serverError = error;
        }
    }

    private void respond(Socket socket) throws IOException {
        BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        String[] request = input.readLine().split(" ");
        String method = request[0], path = request[1];
        requests.add(method + " " + path);
        String header;
        int length = 0;
        while ((header = input.readLine()) != null && !header.isEmpty()) {
            if (header.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                length = Integer.parseInt(header.substring(15).trim());
            }
        }
        char[] form = new char[length];
        int offset = 0, count;
        while (offset < length && (count = input.read(form, offset, length - offset)) >= 0) offset += count;
        String body = URLDecoder.decode(new String(form, 0, offset), "UTF-8");
        if (path.equals("/cover.png") && method.equals("GET") && coverPng != null) {
            try {
                if (!allowCover.await(10, TimeUnit.SECONDS)) throw new IOException("等待书封响应超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            OutputStream output = socket.getOutputStream();
            output.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: "
                    + coverPng.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            output.write(coverPng);
            output.flush();
            return;
        }
        String html = null;
        if (path.equals("/shuhaige/search.html") && method.equals("POST")
                && (body.contains("searchkey=林舟") || body.contains("searchkey=海上来信"))) {
            html = "<div id=sitembox><dl><dd><h3><a href='/other/'>海上来信</a></h3></dd>"
                    + "<dd></dd><dd><span>作者：林舟</span></dd><dd class='" + (parallelSite == null ? "intro" : "intro book_des") + "'>"
                    + (parallelSite == null ? "渔村少年收到了一封..." : "渔村少年收到了一封来自远海的信。")
                    + "</dd></dl></div>";
        } else if (path.equals("/s.php") && method.equals("POST") && body.contains("s=林舟")) {
            html = "<div class=menu><div><ul><li><span class=name><a href='/book/7/'>海上来信</a></span>"
                    + "<span class=zuo><a>林舟</a></span></li></ul></div></div>";
        } else if (parallelSite != null && path.equals("/shuhaige/other/")) {
            html = "<div id=intro><p>渔村少年收到了一封来自远海的信。</p></div><dl><dt>海上来信</dt><dt>目录</dt>"
                    + "<dd><a href='/parts/1'>第一章 出港</a></dd><dd><a href='/parts/2'>第二章 远帆</a></dd>"
                    + "<dd><a href='/parts/3'>第三章 归航</a></dd></dl>"
                    + "<select id=ranges><option value='./'>1-3章</option><option value='?page=2'>4-5章</option></select>";
        } else if (parallelSite != null && path.equals("/shuhaige/other/?page=2")) {
            try {
                if (!allowDirectoryContinuation.await(15, TimeUnit.SECONDS)) throw new IOException("等待允许发送目录后页超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            html = "<dl><dt>海上来信</dt><dt>目录</dt><dd><a href='/parts/1'>第一章 出港</a></dd>"
                    + "<dd><a href='/parts/4'>第四章 靠岸</a></dd>"
                    + "<dd><a href='/parts/5'>第五章 展信</a></dd></dl>";
        } else if (parallelSite != null && path.equals("/shuhaige/parts/1")) {
            html = "<div id=content><p>桅顶的蓝旗升了起来，船长松开最后一道缆绳。</p>"
                    + "<p>船身穿过晨雾，小渔村被留在了身后。</p><p>林舟打开了那封信。</p></div>"
                    + "<a id=pager_next href='/parts/1b'>下一页</a>";
        } else if (parallelSite != null && path.equals("/shuhaige/parts/1b")) {
            try {
                if (!allowChapterContinuation.await(15, TimeUnit.SECONDS)) throw new IOException("等待允许发送首章续页超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            html = "<div id=content><p>岸边最后一盏灯熄灭了。</p></div><a id=pager_next href='/parts/2'>下一章</a>";
        } else if (parallelSite != null && (path.equals("/shuhaige/parts/2") || path.equals("/shuhaige/parts/3"))) {
            html = "<div id=content><p>船上又过了一天。</p></div>";
        } else if (path.equals("/shuhaige/other/")) {
            html = alternateSourceFixture
                    ? "<div id=intro><p>渔村少年收到了一封来自远海的信。</p></div><dl><dt>海上来信</dt>"
                    + "<dt>目录</dt><dd><a href='/b/1'>第一章 出港</a></dd>"
                    + "<dd><a href='/b/2'>第二章 归航</a></dd>"
                    + "<dd><a href='/b/3'>第四章 替代</a></dd></dl>"
                    : "<div id=intro><p>渔村少年收到了一封来自远海的信。</p></div>";
        } else if (path.startsWith("/prefetch/")) {
            html = "<div id=intro>海风" + path.split("/")[2] + "的简介</div>";
        } else if (path.equals("/slow-intro/") || path.equals("/slow-empty/")) {
            try {
                if (!allowIntro.await(10, TimeUnit.SECONDS)) throw new IOException("等待图书详情响应超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            html = path.equals("/slow-empty/") ? "<h1>旧乙</h1>" : "<div id=intro>旧书的迟到简介。</div>";
        } else if (path.equals("/book/7/")) {
            html = "<h1>海上来信</h1>";
        } else if (path.equals("/newbook/7/") && method.equals("GET")) {
            if (eightChapterFixture) {
                StringBuilder chapters = new StringBuilder("<div class=menu><div class=border><ul>");
                for (int i = 1; i <= 8; i++) chapters.append("<li><a href='/chapter/").append(i)
                        .append("'>第").append(chineseNumber(i)).append("章 出港</a></li>");
                html = chapters.append("</ul></div></div>").toString();
            } else {
                html = "<div class=menu><div class=border><ul><li><a href='/one'>第一章 出港</a></li>"
                        + "<li><a href='/two'>第二章 归航</a></li></ul></div></div>";
            }
        } else if (path.equals("/one") || path.equals("/two")) {
            boolean first = path.equals("/one");
            html = "<div id=neirong><h1>" + (first ? "第一章 出港" : "第二章 归航")
                    + "</h1><div id=txt>" + (first ? "木舟驶出港口。" : "灯塔亮起来了。") + "</div></div>";
        } else if (eightChapterFixture && path.matches("/chapter/[1-8]")) {
            int number = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
            if ((holdFourthChapter && number == 4) || (holdSecondChapter && number == 2)) {
                if (number == 4) fourthChapterRequested.countDown();
                try {
                    if (!allowChapterContinuation.await(10, TimeUnit.SECONDS))
                        throw new IOException("等待第" + number + "章响应超时");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            if (holdFinalChapter && number == 8) {
                lastChapterRequested.countDown();
                try {
                    if (!allowLastChapter.await(10, TimeUnit.SECONDS)) throw new IOException("未收到继续下载信号");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            if (!unavailableChapters.contains(number)
                    && !(unavailableChapter503 && number == 4)
                    && !(firstChapterFailureFixture && number == 1)) {
                html = "<div id=neirong><h1>第" + chineseNumber(number) + "章 出港</h1><div id=txt>第"
                        + chineseNumber(number) + "章正文。"
                        + (number == 3 && longThirdChapter ? String.join("", Collections.nCopies(100, "<br>海上风浪渐起。")) : "")
                        + (number == 1 && !shortChapterFixture ? "所有渔船都离开了码头，只留下划过水面的桨声。岸上的人站了很久，直到连最后一片船帆都消失在晨雾中。"
                        + "<br>详情摘录以后的最后一段。" : "") + "</div></div>";
            }
        } else if (alternateSourceFixture && path.matches("/shuhaige/b/[1-3]")) {
            int number = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
            String title = number == 3 ? "第四章 替代" : number == 1 ? "第一章 出港" : "第二章 归航";
            html = "<div class=bookname><h1>" + title + "</h1></div><div id=content>"
                    + (number == 3 ? "备用书源正文验证通过。" : "书海阁第" + number + "章正文。") + "</div>";
        }
        byte[] data = (html == null ? "" : html).getBytes(StandardCharsets.UTF_8);
        String status = html != null ? "200 OK" : (unavailableChapter503 && path.equals("/chapter/4")
                || firstChapterFailureFixture && path.equals("/chapter/1"))
                ? "503 Service Unavailable" : "404 Not Found";
        String headers = "HTTP/1.1 " + status
                + "\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Length: " + data.length + "\r\nConnection: close\r\n\r\n";
        OutputStream output = socket.getOutputStream();
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        output.write(data);
        output.flush();
    }

    private static String read(InputStream input) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048];
            int count;
            while ((count = in.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return bytes.toString("UTF-8");
        }
    }

    private static String chineseNumber(int number) {
        String[] digits = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
        return digits[number];
    }

    private void openReadingMenu() {
        assertTrue(view(ReadingView.class::isInstance).performClick());
        idle();
        assertNotNull(view(ReadingMenu.class::isInstance));
    }

    private void chooseFirst(ListView list) {
        list.performItemClick(list.getAdapter().getView(0, null, list), 0, 0);
        idle();
    }

    private static void idle() { shadowOf(Looper.getMainLooper()).idle(); }

    private void await(BooleanSupplier predicate) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        do {
            idle();
            if (serverError != null) throw new AssertionError("测试站点未完成请求", serverError);
            if (predicate.getAsBoolean()) return;
            Thread.sleep(15);
        } while (System.nanoTime() < end);
        fail("等待界面超时，已收到的请求为 " + requests);
    }

    private void click(String name) {
        View target = label(name);
        assertNotNull(name, target);
        assertTrue(name, target.performClick());
        idle();
    }

    private View label(String text) {
        return view(v -> text.contentEquals(String.valueOf(v.getContentDescription()))
                || (v instanceof TextView && text.contentEquals(((TextView) v).getText())));
    }

    private View view(Predicate<View> test) {
        return find(activity.findViewById(android.R.id.content), test);
    }

    private static View findText(View root, String text) {
        return find(root, v -> v instanceof TextView && ((TextView) v).getText().toString().contains(text));
    }

    private static View find(View view, Predicate<View> test) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (test.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), test);
                if (found != null) return found;
            }
        }
        return null;
    }
}
