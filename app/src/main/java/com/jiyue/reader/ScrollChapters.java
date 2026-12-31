package com.jiyue.reader;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** A native scroller with a bounded chapter window. Positions use the original section text. */
final class ScrollChapters extends ScrollView {
    interface Observer {
        void at(int chapter, CharSequence text, int offset, boolean atEnd);
    }

    private final Book book;
    private final Observer observer;
    private final ReaderHighlight highlight;
    private final LinearLayout stack;
    private final OverScroller inertia;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ExecutorService bodyLoader;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Request> pending = new HashMap<>();
    private final Map<Integer, IOException> onlineFailures = new HashMap<>();
    private final Map<Integer, IOException> localFailures = new HashMap<>();
    private final OnlineBookStore.Listener chapterPublished = this::onChapterAvailable;
    private final Runnable onReadBack;
    private int current = -1, anchor, restore = -1, bias;
    private int reportedChapter = -1, reportedOffset;
    private boolean reportedEnd;
    private int ink;
    private float size = 20, spacing = ReadingSettings.DEFAULT_LINE_HEIGHT;
    private int margin;
    private Typeface font = Typeface.DEFAULT;
    private boolean closed, stoppedMotion;
    private boolean userScroll, autoRead, preserveViewport, readBackFromEnd;
    private float fraction;
    private boolean onlineWindowEnabled, localOnly;
    private final Runnable fill = this::fillNeighbors;
    private boolean inertiaRunning;
    private int inertiaLastY;

    ScrollChapters(Context context, Book book, ReaderHighlight highlight, ExecutorService bodyLoader,
                   Observer observer, Runnable onReadBack) {
        super(context);
        this.book = book;
        this.highlight = highlight;
        inertia = new OverScroller(context);
        this.bodyLoader = bodyLoader;
        this.observer = observer;
        this.onReadBack = onReadBack;
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        stack = Ui.column(context);
        addView(stack);
        if (book.isOnline()) OnlineBookStore.addListener(chapterPublished);
    }

    void style(int foreground, Typeface face, float sp, int marginPx, float lineSpacing) {
        boolean reflow = face != font || size != sp || margin != marginPx || spacing != lineSpacing;
        if (reflow) remember();
        ink = foreground;
        font = face;
        size = sp;
        margin = marginPx;
        spacing = lineSpacing;
        for (int i = 0; i < stack.getChildCount(); i++) {
            ChapterView v = (ChapterView) stack.getChildAt(i);
            if (reflow) apply(v, v.section.source);
            else v.setTextColor(ink);
        }
    }

    void show(int chapter, String text, int offset) {
        clear();
        current = chapter;
        anchor = Math.max(0, Math.min(offset, text.length()));
        restore = chapter;
        bias = 0;
        add(chapter, text);
        requestLayout();
        if (!book.isOnline()) post(fill);
    }

    void clear() {
        removeCallbacks(fill);
        // Switching layouts keeps the same online window and its in-flight reads.
        if (!book.isOnline() || closed) cancelOutside(-1);
        preserveViewport = false;
        readBackFromEnd = false;
        current = restore = -1;
        fraction = 0;
        stack.setPadding(0, 0, 0, 0);
        onlineWindowEnabled = false;
        reportedChapter = -1;
        // Consume the zero-velocity fling now. Otherwise its first draw can restore the old
        // scroll Y after onLayout has already positioned the new chapter at the spoken line.
        stopMotion();
        stack.removeAllViews();
        scrollTo(0, 0);
    }

    void close() {
        closed = true;
        OnlineBookStore.removeListener(chapterPublished);
        clear();
        loader.shutdownNow();
    }

    private Map<Integer, IOException> failures() {
        return localOnly || !book.isOnline() ? localFailures : onlineFailures;
    }

    void setLocalOnly(boolean enabled) {
        if (localOnly == enabled) return;
        pauseOnlineRequests(-1);
        localOnly = enabled;
        localFailures.clear();
    }

    void chapterLoaded(int chapter) {
        failures().remove(chapter);
    }

    void chapterFailed(int chapter, IOException error) {
        if (book.isOnline()) failures().put(chapter, error);
    }

    private void onChapterAvailable(String bookId, int chapter) {
        if (!book.id.equals(bookId)) return;
        main.post(() -> {
            if (closed || localOnly || !onlineFailures.containsKey(chapter)
                    || !OnlineBookStore.isChapterAvailable(getContext(), book, chapter)) return;
            onlineFailures.remove(chapter);
            if (onlineWindowEnabled && chapter > current && chapter <= current + 2) {
                request(chapter, true);
            }
        });
    }

    void startOnlineWindow(int displayed, boolean scrolling) {
        onlineWindowEnabled = scrolling;
        cancelOutside(displayed);
        if (scrolling) fillNeighbors();
        else {
            request(displayed + 1);
            request(displayed + 2);
        }
    }

    // A jump into the prefetch window takes ownership of the existing read.
    Runnable takePending(int chapter, BiConsumer<String, IOException> completion) {
        Request request = pendingBody(chapter);
        if (request == null) return null;
        pending.remove(chapter);
        request.foreground = completion;
        return request::cancel;
    }

    private Request pendingBody(int chapter) {
        Request request = pending.get(chapter);
        // A queued cache check can sit behind a later network request. Only replace it
        // before the worker starts, so an in-flight download keeps its original owner.
        if (request != null && request.prefetch && request.queued.get()
                && OnlineBookStore.isChapterAvailable(getContext(), book, chapter)
                && request.queued.getAndSet(false)) {
            pending.remove(chapter);
            request.cancel();
            return null;
        }
        return request;
    }

    void pauseOnlineRequests(int target) {
        if (!book.isOnline()) return;
        onlineWindowEnabled = false;
        removeCallbacks(fill);
        cancelOutside(target);
    }

    private void cancelOutside(int displayed) {
        pending.entrySet().removeIf(entry -> {
            int chapter = entry.getKey();
            if (displayed >= 0 && chapter > displayed && chapter <= displayed + 2) return false;
            entry.getValue().cancel();
            return true;
        });
    }

    void setAutoRead(boolean enabled) {
        autoRead = enabled;
        stopMotion();
        resetFraction();
        remember();
        // The footer disappears on exit. Keep the anchor until the larger viewport is measured.
        preserveViewport = !enabled;
        readBackFromEnd = false;
        requestLayout();
    }

    private void stopMotion() {
        stopInertia();
        super.fling(0);
        computeScroll();
    }

    @Override public void fling(int velocityY) {
        stopInertia();
        super.fling(0);
        // Clear ScrollView's internal zero-velocity frame on every exit path.
        super.computeScroll();
        if (autoRead || velocityY == 0) return;
        inertiaLastY = 0;
        inertia.fling(0, 0, 0, velocityY, 0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
        inertiaRunning = !inertia.isFinished();
        if (inertiaRunning) postInvalidateOnAnimation();
    }

    @Override public void computeScroll() {
        if (!inertiaRunning) {
            super.computeScroll();
            return;
        }

        boolean active = inertia.computeScrollOffset();
        int scrollerY = inertia.getCurrY();
        int delta = scrollerY - inertiaLastY;
        inertiaLastY = scrollerY;
        boolean layoutUnready = restore >= 0 || isLayoutRequested() || getHeight() <= 0;

        if (delta != 0) {
            // Chapter mutations may temporarily invalidate the layout anchor. Consume this
            // frame's displacement and continue from the next frame without compensation.
            if (!layoutUnready) {
                int direction = delta < 0 ? -1 : 1;
                if (!canScrollVertically(direction)) {
                    stopInertia();
                    return;
                }
                int before = getScrollY();
                scrollTo(0, before + delta);
                int actual = getScrollY() - before;
                if (actual != delta) {
                    stopInertia();
                    return;
                }
            }
        }

        if (!active || inertia.isFinished()) {
            stopInertia();
        } else {
            postInvalidateOnAnimation();
        }
    }

    private void stopInertia() {
        if (!inertiaRunning) return;
        inertiaRunning = false;
        inertia.abortAnimation();
    }

    void smoothScrollToReading(int x, int y) {
        stopInertia();
        super.smoothScrollTo(x, y);
    }

    void smoothScrollByReading(int dx, int dy) {
        stopInertia();
        super.smoothScrollBy(dx, dy);
    }

    void cancelMotionForNavigation() {
        stopMotion();
    }

    private void resetFraction() {
        if (fraction == 0) return;
        fraction = 0;
        invalidate();
    }

    boolean ready() {
        return current >= 0 && restore < 0 && !isLayoutRequested() && getHeight() > 0;
    }

    private ChapterView lastContiguous() {
        ChapterView last = node(current);
        if (last == null) return null;
        int index = stack.indexOfChild(last);
        while (++index < stack.getChildCount()) {
            ChapterView next = (ChapterView) stack.getChildAt(index);
            if ((Integer) next.getTag() != (Integer) last.getTag() + 1) break;
            last = next;
        }
        return last;
    }

    String lastText() {
        return lastContiguous().section.source;
    }

    private int autoLimit() {
        TextView last = lastContiguous();
        if (last == null) return 0;
        return Math.max(last.getBottom() - getHeight(), windowLimit(last));
    }

    private int windowLimit(TextView last) {
        if (book.isOnline() && (Integer) last.getTag() < book.chapterCount() - 1) {
            // A full window of short chapters can advance by one chapter before the next fill.
            if ((Integer) last.getTag() == current + 2) return measuredTop(node(current + 1));
            return measuredTop(node(current));
        }
        return 0;
    }

    private int measuredTop(View body) {
        int top = 0;
        for (int i = 0; i < stack.getChildCount(); i++) {
            View child = stack.getChildAt(i);
            if (child == body) break;
            top += child.getMeasuredHeight();
        }
        return top;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // Save the old line before ChapterView recalculates tracking for the new width.
        if (getWidth() > 0 && MeasureSpec.getSize(widthSpec) != getWidth()) remember();
        super.onMeasure(widthSpec, heightSpec);
        if (!autoRead && !preserveViewport) return;
        TextView last = lastContiguous();
        if (last == null) return;
        int target = getScrollY();
        ChapterView body = node(restore);
        if (body != null && body.getLayout() != null)
            target = measuredTop(body) + lineTop(body, anchor) + bias;
        if (autoRead) target = Math.max(target, windowLimit(last));
        int bottom = measuredTop(last) + last.getMeasuredHeight();
        // fillViewport already fills a short screen at Y=0.
        int padding = target <= 0 ? 0 : Math.max(0, target + getMeasuredHeight() - bottom);
        if (padding == 0) preserveViewport = false;
        if (stack.getPaddingBottom() != padding) {
            stack.setPadding(0, 0, 0, padding);
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    boolean advance(int pixels, float remainder) {
        int limit = autoLimit();
        int target = Math.max(getScrollY(), Math.min(limit, getScrollY() + pixels));
        scrollTo(0, target);
        fraction = getScrollY() < limit ? remainder : 0;
        invalidate();
        return getScrollY() < limit || autoLimit() > getScrollY();
    }

    boolean manualStep(int pixels) {
        resetFraction();
        int before = getScrollY();
        scrollTo(0, Math.min(Math.max(before, autoLimit()), before + pixels));
        return before != getScrollY();
    }

    int missingChapter() {
        TextView last = lastContiguous();
        if (last == null || getScrollY() < autoLimit()) return -1;
        int next = (Integer) last.getTag() + 1;
        return failures().containsKey(next) ? next : -1;
    }

    IOException boundaryFailure(int chapter) {
        return failures().get(chapter);
    }

    @Override protected void onOverScrolled(int x, int y, boolean clampedX, boolean clampedY) {
        if (autoRead) {
            int limit = Math.max(getScrollY(), autoLimit());
            if (y > limit) {
                y = limit;
                clampedY = true;
            }
        }
        super.onOverScrolled(x, y, clampedX, clampedY);
    }

    private void fillNeighbors() {
        if (current < 0 || closed || (book.isOnline() && !onlineWindowEnabled)) return;
        int top = getScrollY(), height = getHeight();
        for (int i = stack.getChildCount() - 1; i >= 0; i--) {
            View v = stack.getChildAt(i);
            if (Math.abs((Integer) v.getTag() - current) > 1 && v.getHeight() > 0
                    && (v.getBottom() < top - height || v.getTop() > top + 2 * height)) {
                if ((Integer) v.getTag() < current) remember();
                stack.removeViewAt(i);
            }
        }
        if (!book.isOnline()) {
            request(current + 1);
            request(current - 1);
            View first = stack.getChildAt(0);
            View last = stack.getChildAt(stack.getChildCount() - 1);
            if (last != null && last.getHeight() > 0 && last.getBottom() < top + 2 * height)
                request((Integer) last.getTag() + 1);
            if (first != null && first.getHeight() > 0 && top - first.getTop() < height)
                request((Integer) first.getTag() - 1);
            return;
        }
        // Keep the automatic window forward-only and bounded. A newly inserted chapter must
        // never trigger another fill pass; otherwise short chapters can walk the whole book.
        request(current + 1);
        request(current + 2);
        userScroll = false;
    }

    private void request(int chapter) {
        request(chapter, false);
    }

    private void request(int chapter, boolean localRead) {
        if (chapter < 0 || chapter >= book.chapterCount() || node(chapter) != null) return;
        if (onlineWindowEnabled ? pendingBody(chapter) != null : pending.containsKey(chapter)) return;
        if (failures().containsKey(chapter)) {
            if (localOnly || !book.isOnline()
                    || !OnlineBookStore.isChapterAvailable(getContext(), book, chapter)) return;
            onlineFailures.remove(chapter);
            if (!onlineWindowEnabled) return;
            localRead = true;
        }
        // A cached neighbor must remain readable while a later network request is blocked.
        if (!localRead && onlineWindowEnabled && !localOnly
                && OnlineBookStore.isChapterAvailable(getContext(), book, chapter)) localRead = true;
        Request request = new Request(chapter, localOnly || localRead);
        pending.put(chapter, request);
        request.task = (localRead ? bodyLoader : loader).submit(request);
    }

    private final class Request implements Runnable {
        final int chapter;
        final boolean localRead;
        final AtomicBoolean queued = new AtomicBoolean(true);
        boolean prefetch;
        Future<?> task;
        BiConsumer<String, IOException> foreground;

        Request(int chapter, boolean localRead) {
            this.chapter = chapter;
            this.localRead = localRead;
            prefetch = book.isOnline() && !onlineWindowEnabled && !localRead;
        }

        void cancel() {
            foreground = null;
            task.cancel(true);
        }

        @Override public void run() {
            if (prefetch && !queued.getAndSet(false)) return;
            try {
                String text;
                if (prefetch) text = OnlineBookStore.prefetch(getContext(), book, chapter);
                else if (localRead) text = book.readLocalText(chapter);
                else text = book.readChapter(chapter);
                main.post(() -> complete(text, null));
            } catch (IOException error) {
                main.post(() -> complete(null, error));
            }
        }

        private void complete(String text, IOException error) {
            // Cancellation may race a queued callback or a new request for this chapter.
            if (foreground == null && pending.get(chapter) != this) {
                return;
            }
            if (text == null && error == null && (foreground != null || onlineWindowEnabled)) {
                // The page prefetch found a file, but the reader now needs its contents.
                prefetch = false;
                task = bodyLoader.submit(this);
                return;
            }
            if (foreground != null) {
                foreground.accept(text, error);
                return;
            }
            pending.remove(chapter);
            if (error != null) {
                // Publication may have reached the UI before the original read's failure.
                if (!localRead && book.isOnline()
                        && OnlineBookStore.isChapterAvailable(getContext(), book, chapter)) {
                    if (onlineWindowEnabled) request(chapter, true);
                    return;
                }
                failures().put(chapter, error);
                if (restore >= 0 || autoRead) requestLayout();
                return;
            }
            if (book.isOnline() && !onlineWindowEnabled) {
                return;
            }
            if (node(chapter) != null || (node(chapter - 1) == null && node(chapter + 1) == null)) {
                return;
            }
            if (chapter < current) remember();
            add(chapter, text);
            // The second neighbor may have finished before the gap was filled.
            if (book.isOnline() && chapter == current + 1 && chapter + 1 < book.chapterCount()
                    && node(chapter + 1) == null && !pending.containsKey(chapter + 1)
                    && OnlineBookStore.isChapterAvailable(getContext(), book, chapter + 1)) {
                request(chapter + 1, true);
            }
        }
    }

    private final class ChapterView extends TextView {
        ReaderText section;
        int textWidth;

        ChapterView(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
            if (width > 0 && width != textWidth) setSection(section.source, width);
            super.onMeasure(widthSpec, heightSpec);
        }

        void setSection(String text, int width) {
            textWidth = width;
            section = new ReaderText(book, (Integer) getTag(), text, getPaint(), width, spacing);
            setText(section.styled);
        }

        int offsetAt(int y) {
            Layout lines = getLayout();
            int line = lines.getLineForVertical(Math.max(0, y - getTop() - getPaddingTop()));
            return section.sourceOffset(lines.getLineStart(line));
        }
    }

    private void add(int chapter, String text) {
        ChapterView body = new ChapterView(getContext());
        body.setIncludeFontPadding(false);
        if (android.os.Build.VERSION.SDK_INT >= 28) body.setFallbackLineSpacing(false);
        body.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        body.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        body.setPaintFlags(body.getPaintFlags() | Paint.SUBPIXEL_TEXT_FLAG);
        body.setTag(chapter);
        apply(body, text);
        int index = 0;
        while (index < stack.getChildCount() && (Integer) stack.getChildAt(index).getTag() < chapter) index++;
        stack.addView(body, index, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
    }

    private void apply(ChapterView body, String text) {
        body.setTypeface(font);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        body.setTextColor(ink);
        body.setSection(text, getWidth() - 2 * margin);
        int v = Ui.dp(getContext(), 7);
        int chapter = (Integer) body.getTag();
        int top = body.section.hasHeading ? Math.round(body.getTextSize()) : v;
        // Between chapters the preceding bottom padding supplies part of the 28dp header space.
        if (chapter > 0 && body.section.hasHeading) top += Ui.dp(getContext(), 28) - v;
        body.setPadding(margin, top, margin, v);
    }

    private ChapterView node(int chapter) { return stack.findViewWithTag(chapter); }

    int firstVisibleOffset() {
        ChapterView body = node(current);
        if (restore >= 0 || body == null || body.getLayout() == null) return -1;
        return body.offsetAt(getScrollY());
    }

    boolean shows(ReadAloudState state) {
        ChapterView body = node(state.chapter);
        if (restore >= 0 || body == null || body.getLayout() == null
                || !state.matchesSentence(body.section.source)) return false;
        Layout layout = body.getLayout();
        int line = layout.getLineForOffset(body.section.layoutOffset(state.sentenceStart()));
        int top = body.getTop() + body.getPaddingTop() - getScrollY();
        return top + layout.getLineTop(line) < getHeight() && top + body.section.glyphBottom(layout, line) > 0;
    }

    boolean follow(ReadAloudState state) {
        ChapterView body = node(state.chapter);
        if (body == null || body.getLayout() == null) return false;
        if (state.matchesSentence(body.section.source)) {
            int y = vertical(body, state.sentenceStart()) - Math.round(getHeight() * .14f);
            if (y > getScrollY()) {
                if (autoRead) scrollTo(0, Math.min(y, autoLimit()));
                else smoothScrollToReading(0, y);
            }
        }
        return true;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        canvas.save();
        canvas.translate(0, -fraction);
        super.dispatchDraw(canvas);
        int chapter = highlight.chapter();
        ChapterView body = chapter < 0 ? null : node(chapter);
        if (body != null && body.getLayout() != null) {
            canvas.translate(body.getLeft() + body.getTotalPaddingLeft(), body.getTop() + body.getTotalPaddingTop());
            highlight.draw(canvas, chapter, body.getLayout(), body.section);
        }
        canvas.restore();
    }

    private void remember() {
        if (restore >= 0 || current < 0) return;
        ChapterView body = node(current);
        if (body == null || body.getLayout() == null) return;
        restore = current;
        bias = getScrollY() - vertical(body, anchor);
    }

    private int vertical(ChapterView body, int offset) {
        return body.getTop() + lineTop(body, offset);
    }

    private int lineTop(ChapterView body, int offset) {
        if (offset == 0) return 0;
        Layout lines = body.getLayout();
        int line = lines.getLineForOffset(Math.min(body.section.layoutOffset(offset), Math.max(0, body.length() - 1)));
        return body.getPaddingTop() + lines.getLineTop(line);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (current >= 0 && restore < 0) remember();
        super.onSizeChanged(w, h, oldW, oldH);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!book.isOnline() && current >= 0) {
            removeCallbacks(fill);
            post(fill);
        }
        if (restore < 0) {
            ChapterView currentView = node(current);
            if (current >= 0 && currentView != null) notifyPosition(currentView);
            return;
        }
        ChapterView body = node(restore);
        if (body == null || body.getLayout() == null) return;
        int wanted = Math.max(0, vertical(body, anchor) + bias);
        scrollTo(0, wanted);
        if (book.isOnline()) {
            boolean needsFollowingContent = getScrollY() < wanted && current + 1 < book.chapterCount();
            if (needsFollowingContent) {
                int limit = Math.min(book.chapterCount() - 1, current + 2);
                for (int chapter = current + 1; chapter <= limit; chapter++) {
                    if (failures().containsKey(chapter)) break;
                    if (node(chapter) == null) return;
                }
            }
        }
        if (!book.isOnline()) {
            View first = stack.getChildAt(0), last = stack.getChildAt(stack.getChildCount() - 1);
            int firstChapter = (Integer) first.getTag(), lastChapter = (Integer) last.getTag();
            if (getScrollY() < wanted && lastChapter < book.chapterCount() - 1
                    && !failures().containsKey(lastChapter + 1)) {
                request(lastChapter + 1);
                return;
            }
            if (lastChapter == book.chapterCount() - 1 && last.getBottom() - first.getTop() < getHeight()
                    && firstChapter > 0 && !failures().containsKey(firstChapter - 1)) {
                request(firstChapter - 1);
                return;
            }
        }
        // Layout restoration must not fetch chapters. The visible chapter was explicitly
        // requested by the reader; adjacent content is fetched by the bounded fill pass.
        restore = -1;
        if (getScrollY() == wanted) notifyPosition(body);
        else recordViewport();
    }

    @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        if (current < 0 || restore >= 0 || closed || getVisibility() != VISIBLE) return;
        if (y < oldY) {
            onReadBack.run();
            if (preserveViewport) {
                readBackFromEnd = true;
                requestLayout();
            }
        } else if (y > oldY) readBackFromEnd = false;
        recordViewport();
        if (onlineWindowEnabled && userScroll && y < oldY && current > 0) {
            request(current - 1);
        }
    }

    private void recordViewport() {
        int y = getScrollY();
        for (int i = 0; i < stack.getChildCount(); i++) {
            ChapterView v = (ChapterView) stack.getChildAt(i);
            if (y >= v.getBottom() || v.getLayout() == null) continue;
            int chapter = (Integer) v.getTag();
            anchor = v.offsetAt(y);
            current = chapter;
            if (!book.isOnline()) {
                if (!autoRead) {
                    failures().remove(current + 1);
                    failures().remove(current + 2);
                }
                removeCallbacks(fill);
                post(fill);
            }
            notifyPosition(v);
            break;
        }
    }

    private void notifyPosition(ChapterView view) {
        // Shrinking the padding makes the new position the physical bottom again.
        boolean atEnd = !readBackFromEnd && atBookEdge(1);
        if (current == reportedChapter && anchor == reportedOffset && atEnd == reportedEnd) return;
        reportedChapter = current;
        reportedOffset = anchor;
        reportedEnd = atEnd;
        observer.at(current, view.section.source, anchor, atEnd);
    }

    boolean caughtFling() { return stoppedMotion; }

    boolean atBookEdge(int step) {
        if (autoRead && step > 0) {
            TextView end = lastContiguous();
            return end != null && (Integer) end.getTag() == book.chapterCount() - 1
                    && end.getBottom() <= getScrollY() + getHeight();
        }
        if (stack.getChildCount() == 0 || canScrollVertically(step)) return false;
        View end = stack.getChildAt(step < 0 ? 0 : stack.getChildCount() - 1);
        return ((Integer) end.getTag()) == (step < 0 ? 0 : book.chapterCount() - 1);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            stoppedMotion = inertiaRunning;
            stopInertia();
            if (autoRead) resetFraction();
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) userScroll = true;
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        boolean intercepted = super.onInterceptTouchEvent(event);
        if (intercepted && event.getActionMasked() == MotionEvent.ACTION_DOWN) stoppedMotion = true;
        return intercepted;
    }
}
