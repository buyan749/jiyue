package com.jiyue.reader;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Looper;
import android.text.Layout;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w412dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ScrollPositionTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    // Three one-line chapters with headings still fit when the auto-read footer is visible.
    private static final int WIDTH = 360, HEIGHT = 480;
    private ActivityController<Activity> host;
    private ReadingView reader;
    private Book book;
    private float progress;
    private int current = -1;
    private int savedChapter, savedOffset;
    private int pageTaps;

    private void open(String... chapters) throws IOException {
        File dir = temp.newFolder();
        ChapterWriter writer = new ChapterWriter(dir);
        for (int i = 0; i < chapters.length; i++) {
            writer.start("第" + (i + 1) + "章");
            writer.append(chapters[i]);
        }
        writer.finish("滚屏样本");
        host = Robolectric.buildActivity(Activity.class).setup();
        book = Book.load(dir);
        reader = new ReadingView(host.get(), book, 0, 0, new ReadingView.Listener() {
            public void onPosition(int chapter, int offset) {
                savedChapter = chapter;
                savedOffset = offset;
            }
            public void onChapterChanged(int chapter) { current = chapter; }
            public void onBookProgress(float fraction) { progress = fraction; }
            public void onReadError(String error) { fail(error); }
            public void onPageTapped() { pageTaps++; }
        });
        reader.applyStyle(0xffffffff, 0xff262626, Typeface.DEFAULT, 20, 16, 1.35f,
                ReadingSettings.Flip.SCROLL, false);
        host.get().setContentView(reader, new ViewGroup.LayoutParams(WIDTH, HEIGHT));
        layoutReader();
    }

    @After public void close() {
        if (reader != null) reader.close();
        if (host != null) host.pause().stop().destroy();
    }

    @Config(sdk = {26, 34})
    @Test public void paragraphIndentAndSpacingFollowTextSizeWithoutChangingOffsets() throws Exception {
        String text = "第1章\n" + String.join("", Collections.nCopies(8, "山间的小路"))
                + "\n小路。\n　小路。\n　　小路。\n\n小路。\n  小路。\n\t小路。";
        open(text, "相邻章节。");
        await(() -> laidOutChapter(1));
        TextView body = reader.findViewWithTag(0);
        TextView neighbor = reader.findViewWithTag(1);
        for (int size : new int[]{20, 26}) {
            reader.applyStyle(0xffffffff, 0xff262626, Typeface.DEFAULT, size, 20, 1.4f,
                    ReadingSettings.Flip.SCROLL, false);
            layoutReader();
            Layout lines = body.getLayout();
            assertEquals(text, lines.getText().toString());
            assertEquals(0, lines.getPrimaryHorizontal(0), .1f);
            assertEquals(2 * size, lines.getPrimaryHorizontal(text.indexOf('山')), .1f);
            assertEquals(0, lines.getPrimaryHorizontal(lines.getLineStart(2)), .1f);
            assertEquals("第2章\n相邻章节。", neighbor.getText().toString());
            assertEquals(2 * size, neighbor.getLayout().getPrimaryHorizontal("第2章\n".length()), .1f);
            assertEquals(size, body.getPaddingTop());
            assertEquals(size + 28, neighbor.getPaddingTop() + body.getPaddingBottom());
            int second = text.indexOf("小路。");
            for (int at = second; at >= 0; at = text.indexOf("小路。", at + 1)) {
                assertEquals(2 * size, lines.getPrimaryHorizontal(at), 1f);
            }
            int line = lines.getLineForOffset(second);
            int regular = lines.getLineTop(2) - lines.getLineTop(1);
            int separated = lines.getLineTop(line) - lines.getLineTop(line - 1);
            assertEquals(Math.round(size * 1.4f), regular);
            assertEquals(regular + Math.round(size * .7f), separated);
            assertEquals(regular, lines.getLineTop(line + 3) - lines.getLineTop(line + 2));
        }
    }

    @Test public void resizedAutoReadKeepsTheAnchorLineAndRejustifiesToTheNewWidth() throws Exception {
        String text = String.join("", Collections.nCopies(100, "山间的小路向前延伸"));
        open(text);
        await(() -> laidOutChapter(0));
        reader.setAutoRead(true, false);
        layoutReader();
        TextView body = reader.findViewWithTag(0);
        ScrollChapters scroll = (ScrollChapters) body.getParent().getParent();
        assertTrue(reader.advanceAutoRead(340, .5f));
        int anchor = reader.visiblePosition().offset;
        assertTrue(anchor > 0);
        int position = "第1章\n".length() + anchor;
        Layout before = body.getLayout();
        int y = before.getLineTop(before.getLineForOffset(position)) - scroll.getScrollY();
        int width = 425;
        reader.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
        reader.layout(0, 0, width, HEIGHT);
        Layout after = body.getLayout();
        int line = after.getLineForOffset(position);
        assertEquals(width - 32, after.getLineMax(line), 1f);
        assertEquals(y, after.getLineTop(line) - scroll.getScrollY());
        assertTrue(reader.advanceAutoRead(1, 0f));
        assertSame(after, body.getLayout());
    }

    @Test public void addedTitleAppearsOnceAcrossPagesAndDoesNotShiftSavedOffsets() throws Exception {
        String source = String.join("\n", Collections.nCopies(50, "山间的月亮🌙照着小路。"));
        open(source);
        await(() -> laidOutChapter(0));
        ReaderPages pages = ReflectionHelpers.getField(reader, "pages");
        String title = "第1章\n";
        for (boolean dual : new boolean[]{false, true}) {
            reader.applyStyle(0xffffffff, 0xff262626, Typeface.DEFAULT, 20, 16, 1.35f,
                    ReadingSettings.Flip.NONE, false);
            reader.setDoubleColumn(dual);
            reader.goToChapter(0);
            layoutReader();
            assertTrue(pages.pageCount() > 1);
            StringBuilder displayed = new StringBuilder();
            for (int i = 0; i < pages.pageCount(); i++) {
                if (i > 0) assertTrue(reader.turnPage(1));
                int expected = Math.max(0, displayed.length() - title.length());
                assertEquals(expected, reader.visiblePosition().offset);
                reader.flushPosition();
                assertEquals(expected, savedOffset);
                reader.goToOffset(0, savedOffset);
                assertEquals(i, pages.pageIndex());
                AccessibilityNodeInfo info = pages.createAccessibilityNodeInfo();
                displayed.append(info.getText());
                info.recycle();
            }
            assertEquals(title + source, displayed.toString());
        }
    }

    @Test public void seekNearChapterEndKeepsRequestedLineAtTopAfterNeighborLoads() throws Exception {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 60; i++) lines.append("第").append(i).append("行\n");
        String chapter = lines + "倒数第二行\n最后一行";
        int target = chapter.indexOf("倒数第二行");
        open(chapter, lines.toString());
        await(() -> laidOutChapter(0));

        reader.goToPosition(0, target / (float) chapter.length());
        // Force the realistic case where the first layout happens before the worker supplies chapter 2.
        layoutReader();
        assertNull(reader.findViewWithTag(1));
        await(() -> laidOutChapter(1));

        TextView first = reader.findViewWithTag(0);
        ScrollView scroll = (ScrollView) first.getParent().getParent();
        Layout linesOnScreen = first.getLayout();
        int top = scroll.getScrollY() - first.getTop() - first.getPaddingTop();
        assertEquals(target + "第1章\n".length(), linesOnScreen.getLineStart(linesOnScreen.getLineForVertical(top)));
        assertEquals(target, reader.visiblePosition().offset);
        assertEquals(0, current);
    }

    @Test public void nativeScrollingKeepsPartiallyVisibleLineWhenFooterChanges() throws Exception {
        open(String.join("", Collections.nCopies(60, "路过山林。\n")));
        await(() -> laidOutChapter(0));
        ScrollChapters scroll = (ScrollChapters) reader.findViewWithTag(0).getParent().getParent();
        int height = scroll.getHeight();
        scroll.scrollTo(0, 73);
        int offset = reader.visiblePosition().offset;
        reader.setAutoRead(true, false);
        layoutReader();
        assertTrue(scroll.getHeight() < height);
        assertEquals(73, scroll.getScrollY());
        assertEquals(offset, reader.visiblePosition().offset);
        assertTrue(reader.advanceAutoRead(0, .5f));
        assertEquals(73, scroll.getScrollY());
        reader.setAutoRead(false, false);
        layoutReader();
        assertEquals(height, scroll.getHeight());
        assertEquals(73, scroll.getScrollY());
        assertEquals(offset, reader.visiblePosition().offset);
    }

    @Test public void relativeFlingContinuesAcrossChapterRemovalAndReverseInsertion() throws Exception {
        String chapter = String.join("", Collections.nCopies(110, "风吹过山林。\n"));
        open(chapter, chapter, chapter, chapter, chapter, chapter, chapter, chapter);
        await(() -> laidOutChapter(1));
        ScrollChapters scroll = (ScrollChapters) reader.findViewWithTag(0).getParent().getParent();
        TextView second = reader.findViewWithTag(1);
        scroll.scrollTo(0, second.getBottom() - scroll.getHeight() / 2);
        await(() -> laidOutChapter(2));
        layoutReader();

        scroll.fling(12000);
        boolean removedFirst = false;
        boolean continuedAfterRemoval = false;
        ReadingView.VisiblePosition previous = reader.visiblePosition();
        for (int frame = 0; frame < 220; frame++) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
            scroll.computeScroll();
            layoutReader();
            Thread.sleep(2);
            ReadingView.VisiblePosition next = reader.visiblePosition();
            if (next != null && previous != null) assertSmoothLogicalStep(previous, next, 1);
            if (reader.findViewWithTag(0) == null) removedFirst = true;
            if (removedFirst && next != null && previous != null
                    && (next.chapter != previous.chapter || next.offset != previous.offset))
                continuedAfterRemoval = true;
            if (next != null) previous = next;
        }
        assertTrue("forward fling should remove an offscreen chapter", removedFirst);
        assertTrue("forward fling should keep moving after anchor restoration", continuedAfterRemoval);

        scroll.fling(-12000);
        boolean insertedFirst = false;
        boolean continuedAfterInsertion = false;
        previous = reader.visiblePosition();
        for (int frame = 0; frame < 220; frame++) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
            scroll.computeScroll();
            layoutReader();
            Thread.sleep(2);
            ReadingView.VisiblePosition next = reader.visiblePosition();
            if (next != null && previous != null) assertSmoothLogicalStep(previous, next, -1);
            if (reader.findViewWithTag(0) != null) insertedFirst = true;
            if (insertedFirst && next != null && previous != null
                    && (next.chapter != previous.chapter || next.offset != previous.offset))
                continuedAfterInsertion = true;
            if (next != null) previous = next;
        }
        assertTrue("reverse fling should insert the removed chapter", insertedFirst);
        assertTrue("reverse fling should keep moving after insertion", continuedAfterInsertion);
    }

    @Test public void touchingAnActiveFlingStopsItWithoutActivatingTapAndAllowsNextDrag() throws Exception {
        String chapter = String.join("", Collections.nCopies(120, "沿着小路向前走。\n"));
        open(chapter, chapter, chapter);
        await(() -> laidOutChapter(1));
        ScrollChapters scroll = (ScrollChapters) reader.findViewWithTag(0).getParent().getParent();
        scroll.fling(9000);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48));
        int beforeTouch = scroll.getScrollY();
        long downTime = android.os.SystemClock.uptimeMillis();
        dispatchTouch(downTime, downTime, android.view.MotionEvent.ACTION_DOWN, 180, 260);
        assertTrue(scroll.caughtFling());
        dispatchTouch(downTime, downTime + 40, android.view.MotionEvent.ACTION_UP, 180, 260);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350));
        layoutReader();
        assertEquals(0, pageTaps);
        assertEquals(beforeTouch, scroll.getScrollY());

        int beforeDrag = scroll.getScrollY();
        long dragStart = android.os.SystemClock.uptimeMillis();
        dispatchTouch(dragStart, dragStart, android.view.MotionEvent.ACTION_DOWN, 180, 300);
        dispatchTouch(dragStart, dragStart + 16, android.view.MotionEvent.ACTION_MOVE, 180, 270);
        dispatchTouch(dragStart, dragStart + 32, android.view.MotionEvent.ACTION_MOVE, 180, 240);
        dispatchTouch(dragStart, dragStart + 48, android.view.MotionEvent.ACTION_UP, 180, 220);
        assertTrue(scroll.getScrollY() > beforeDrag);
        assertEquals(0, pageTaps);
    }

    @Test public void autoEndKeepsVisibleLineUntilReadingBackAndReleasesExtraSpace() throws Exception {
        open(String.join("", Collections.nCopies(60, "路过山林。\n")), "末章");
        await(() -> laidOutChapter(1));
        ScrollChapters scroll = (ScrollChapters) reader.findViewWithTag(0).getParent().getParent();
        TextView last = reader.findViewWithTag(1);
        View stack = (View) last.getParent();
        int height = scroll.getHeight();
        reader.setAutoRead(true, false);
        layoutReader();
        assertFalse(reader.advanceAutoRead(last.getBottom(), 0));
        assertTrue(reader.reachedEnd());
        int y = scroll.getScrollY();
        assertEquals(last.getBottom() - scroll.getHeight(), y);
        ReadingView.VisiblePosition top = reader.visiblePosition();
        assertEquals(0, top.chapter);
        reader.setAutoRead(false, false);
        layoutReader();
        assertEquals(height, scroll.getHeight());
        assertEquals(y, scroll.getScrollY());
        assertEquals(top.offset, reader.visiblePosition().offset);
        assertEquals(y + height - last.getBottom(), stack.getPaddingBottom());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350));
        assertEquals(1, savedChapter);
        assertEquals(book.readChapter(1).length(), savedOffset);
        scroll.scrollTo(0, y - 10);
        layoutReader();
        assertEquals(y - 10 + height - last.getBottom(), stack.getPaddingBottom());
        scroll.scrollTo(0, 0);
        layoutReader();
        assertEquals(0, stack.getPaddingBottom());
        reader.flushPosition();
        assertEquals(0, savedChapter);
        assertEquals(0, savedOffset);
        assertTrue(progress < 1f);
    }

    @Test public void finalScreenSpanningChaptersRestoresLastPageAndFullProgress() throws Exception {
        open("甲", "乙", "丙");
        await(() -> laidOutChapter(2));
        reader.setAutoRead(true, false);
        layoutReader();
        assertFalse(reader.advanceAutoRead(1, 0));
        assertTrue(reader.reachedEnd());
        reader.setAutoRead(false, true);
        reader.applyStyle(0xffffffff, 0xff262626, Typeface.DEFAULT, 20, 16, 1.35f,
                ReadingSettings.Flip.NONE, false);
        layoutReader();
        assertEquals(2, current);
        assertEquals(2, reader.visiblePosition().chapter);
        assertEquals(1f, progress, 0f);
    }

    @Test public void changingToPagesAfterScrollCompletionSavesTheNewPagePosition() throws Exception {
        open("甲", "乙", "丙");
        await(() -> laidOutChapter(2));
        reader.setAutoRead(true, false);
        layoutReader();
        assertFalse(reader.advanceAutoRead(1, 0));
        reader.setAutoRead(false, false);
        reader.applyStyle(0xffffffff, 0xff262626, Typeface.DEFAULT, 20, 16, 1.35f,
                ReadingSettings.Flip.NONE, false);
        layoutReader();
        reader.flushPosition();
        assertEquals(0, savedChapter);
        assertEquals(0, savedOffset);
        assertTrue(progress < 1f);
    }

    @Test public void shortBookShowsFullProgressAndKeepsFirstVisibleChapterCurrent() throws Exception {
        open("甲", "乙", "丙");
        await(() -> laidOutChapter(2));
        TextView last = reader.findViewWithTag(2);
        ScrollView scroll = (ScrollView) last.getParent().getParent();
        assertFalse(scroll.canScrollVertically(1));
        assertEquals(1f, progress, 0f);
        assertEquals(0, current);
        assertEquals(current, reader.navigationChapter());
        reader.flushPosition();
        assertEquals(0, savedChapter);
        assertEquals(0, savedOffset);
    }

    @Test public void scrolledWindowMarksOnlyTheMatchingChapterAtItsActualScreenPosition() throws Exception {
        String text = "　同一句。\n　同一句。\n　同一句。\n　同一句。\n　同一句。\n　同一句。\n";
        open(text, text, text);
        await(() -> laidOutChapter(2));
        TextView second = reader.findViewWithTag(1);
        ScrollView scroll = (ScrollView) second.getParent().getParent();
        scroll.scrollTo(0, 75);
        assertTrue(scroll.getScrollY() > 0);
        assertEquals(0, current);
        int before = reader.visiblePosition().offset;
        Bitmap normal = render();
        assertEquals(75, scroll.getScrollY());
        reader.setReadAloudState(new ReadAloudState(ReadAloudState.Phase.PAUSED, book.id, "", "",
                "同一句。", "", 1, 3, 0, 1, false, text.length(), text), true);
        Bitmap marked = render();
        int top = scroll.getTop() + ((View) scroll.getParent()).getTop()
                + second.getTop() + second.getPaddingTop() - scroll.getScrollY();
        int bottom = top + second.getLayout().getLineBottom(1);
        top += second.getLayout().getLineTop(1);
        boolean changed = false;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                if (normal.getPixel(x, y) == marked.getPixel(x, y)) continue;
                assertTrue("unexpected highlight y=" + y + ", expected " + top + ".." + bottom,
                        y >= top && y < bottom);
                changed = true;
            }
        }
        assertTrue(changed);
        assertEquals(before, reader.visiblePosition().offset);
        reader.setReadAloudState(ReadAloudState.idle(1), true);
        assertTrue(normal.sameAs(render()));
    }

    @Config(sdk = {26, 34})
    @Test public void jumpToSpokenSentenceSurvivesFirstDrawAtANonzeroScrollOffset() throws Exception {
        String text = String.join("", Collections.nCopies(60, "沿着小路向前走。\n"));
        open(text);
        await(() -> laidOutChapter(0));
        TextView first = reader.findViewWithTag(0);
        int target = first.getLayout().getLineStart(20) - "第1章\n".length();
        reader.goToOffset(0, target + 2);
        layoutReader();
        render();
        assertEquals(target, reader.visiblePosition().offset);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        render();
        assertEquals(target, reader.visiblePosition().offset);
    }

    @Test public void continuousScrollFollowsTheLineWithoutRecreatingTheChapter() throws Exception {
        String text = String.join("", Collections.nCopies(40, "风吹过山林。\n"));
        open(text);
        await(() -> laidOutChapter(0));
        TextView body = reader.findViewWithTag(0);
        ScrollView scroll = (ScrollView) body.getParent().getParent();
        Layout layout = body.getLayout();
        for (int line = 4; line <= 5; line++) {
            reader.setReadAloudState(new ReadAloudState(ReadAloudState.Phase.PLAYING, book.id,
                    "", "", "风吹过山林。", "", 0, 1, layout.getLineStart(line) - "第1章\n".length(),
                    1, false, text.length(), text), true);
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        scroll.computeScroll();
        int y = body.getTop() + body.getPaddingTop() + layout.getLineTop(5) - scroll.getScrollY();
        assertEquals(Math.round(scroll.getHeight() * .14f), y);
        assertSame(body, reader.findViewWithTag(0));
        assertSame(layout, body.getLayout());
        int first = layout.getLineForVertical(scroll.getScrollY() - body.getPaddingTop());
        assertEquals(layout.getLineStart(first) - "第1章\n".length(), reader.visiblePosition().offset);
    }

    @Test public void chapterChangeFollowsContinuousPlaybackOnlyInForegroundText() throws Exception {
        String first = "上句。";
        String second = "\n　下句。";
        open(first, second);
        await(() -> laidOutChapter(1));
        reader.applyStyle(0xffffffff, 0xff262626, Typeface.DEFAULT, 20, 16, 1.35f,
                ReadingSettings.Flip.NONE, false);
        layoutReader();
        ReadAloudState a = new ReadAloudState(ReadAloudState.Phase.PLAYING, book.id, "", "",
                first, "", 0, 2, 0, 1, false, first.length(), first);
        ReadAloudState b = new ReadAloudState(ReadAloudState.Phase.PLAYING, book.id, "", "",
                "下句。", "", 1, 2, 1, 1, false, second.length(), second);
        reader.setReadAloudState(a, true);
        reader.setReadAloudState(b, false);
        assertEquals(0, reader.navigationChapter());
        reader.setReadAloudState(a, true);
        reader.setReadAloudState(ReadAloudState.preparing(book.id, "", "", 1, 2, 0, 1), true);
        reader.setReadAloudState(b, true);
        await(() -> current == 1);
        assertEquals(1, reader.visiblePosition().chapter);
    }

    private Bitmap render() {
        Bitmap image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        reader.draw(new Canvas(image));
        return image;
    }

    private void assertSmoothLogicalStep(ReadingView.VisiblePosition previous,
                                         ReadingView.VisiblePosition next,
                                         int direction) throws IOException {
        int chapterDelta = next.chapter - previous.chapter;
        assertTrue("one fling frame skipped chapters", Math.abs(chapterDelta) <= 1);
        if (direction > 0) {
            assertTrue("forward fling moved back in the book", chapterDelta >= 0);
            if (chapterDelta == 0) {
                assertTrue("forward fling jumped within a chapter", next.offset - previous.offset < 300);
                assertTrue("forward fling reversed within a chapter", next.offset >= previous.offset - 16);
            } else {
                assertTrue("forward fling jumped deep into the next chapter", next.offset < 300);
            }
        } else {
            assertTrue("reverse fling moved forward in the book", chapterDelta <= 0);
            if (chapterDelta == 0) {
                assertTrue("reverse fling jumped within a chapter", previous.offset - next.offset < 300);
                assertTrue("reverse fling reversed within a chapter", next.offset <= previous.offset + 16);
            } else {
                assertTrue("reverse fling jumped deep into the previous chapter",
                        book.readChapter(next.chapter).length() - next.offset < 300);
            }
        }
    }

    private void dispatchTouch(long downTime, long eventTime, int action, float x, float y) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(
                downTime, eventTime, action, x, y, 0);
        try {
            reader.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test public void readyChapterRendersWithoutBackingFileOrPermanentDownloadButton() throws Exception {
        File directory = temp.newFolder();
        Book.writeOnlineIndex(new File(directory, "index"), "首屏样本",
                Collections.singletonList("第一章"), Collections.singletonList("1.html"));
        host = Robolectric.buildActivity(Activity.class).setup();
        reader = new ReadingView(host.get(), Book.load(directory), 0, 0, new ReadingView.Listener() {
            public void onPosition(int chapter, int offset) {}
            public void onChapterChanged(int chapter) { current = chapter; }
            public void onReadError(String error) { fail(error); }
            public void onPageTapped() {}
        }, "正文已经准备好。");
        int ink = 0xffe5e0d2;
        reader.applyStyle(0xff20201f, ink, Typeface.DEFAULT, 20, 16, 1.35f, ReadingSettings.Flip.SCROLL, false);
        host.get().setContentView(reader, new ViewGroup.LayoutParams(WIDTH, HEIGHT));
        await(() -> laidOutChapter(0));
        assertEquals("第一章\n正文已经准备好。", ((TextView) reader.findViewWithTag(0)).getText().toString());
        assertEquals(0, reader.visiblePosition().offset);
        assertEquals("正文已经准备好。", reader.visiblePosition().sentence);
        assertEquals(0, current);

        ArrayList<View> controls = new ArrayList<>();
        reader.findViewsWithText(controls, "下载", View.FIND_VIEWS_WITH_TEXT);
        reader.findViewsWithText(controls, "加书架", View.FIND_VIEWS_WITH_TEXT);
        assertTrue(controls.isEmpty());
    }

    private boolean laidOutChapter(int index) {
        TextView chapter = reader.findViewWithTag(index);
        return chapter != null && chapter.getHeight() > 0;
    }

    private void layoutReader() {
        reader.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
        reader.layout(0, 0, WIDTH, HEIGHT);
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        do {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            layoutReader();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("章节没有在超时时间内完成加载与布局");
    }
}
