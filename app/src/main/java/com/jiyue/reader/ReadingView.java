package com.jiyue.reader;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextClock;
import android.widget.TextView;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

public final class ReadingView extends FrameLayout {
    public static final class VisiblePosition {
        public final int chapter, offset;
        public final String sentence;

        VisiblePosition(int chapter, int offset, String sentence) {
            this.chapter = chapter;
            this.offset = offset;
            this.sentence = sentence == null ? "" : sentence;
        }
    }

    public interface Listener {
        void onPosition(int chapter, int offset);
        void onChapterChanged(int chapter);
        void onReadError(String message);
        default void onReadError(int chapter, int offset, float fraction, String message) {
            onReadError(message);
        }
        void onPageTapped();
        default void onReaderBack() { onPageTapped(); }
        default void onBookProgress(float fraction) {}
        default void onAutoSpeed() {}
        default void onAutoReadReady() {}
    }

    private final Book book;
    private final Listener listener;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private boolean aheadFramePending;
    private final Runnable startAhead = this::startVisibleWindow;
    private final ViewTreeObserver.OnPreDrawListener afterChapterLayout = () -> {
        clearFrameListener();
        post(startAhead);
        return true;
    };
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout header, footer;
    private final TextView heading, pageCount, percentage;
    private final TextView back, autoSpeed;
    private final TextClock clock;
    private final BatteryIcon battery;
    private final FrameLayout body;
    private final ReaderHighlight highlight = new ReaderHighlight();
    private ReadAloudState lastSpoken;
    private final ReaderPages pages;
    private final ScrollChapters scroll;
    private final ProgressBar loading;
    private final Button retry;
    private final Runnable save = this::flushPosition;
    private final int touchSlop;
    private final BroadcastReceiver batteryChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { updateBattery(intent); }
    };

    private String sectionText = "";
    private ReadingSettings.Flip mode = ReadingSettings.Flip.COVER;
    private Runnable cancelRead;
    private int requestNumber, targetChapter, displayed = -1, anchor, side;
    // A completed screen may start before the final chapter. Keep its visible anchor for speech.
    private int completedOffset = -1;
    private int paper, ink;
    private PaperTexture texture;
    private float sizeSp, lineSpacing;
    private Typeface font = Typeface.DEFAULT;
    private boolean singleHand, doubleColumn, closed, receiverRegistered, saveScheduled;
    private boolean applying, pendingRead, atBookEnd;
    private boolean localOnly, autoRead, onAutoSpeed;
    private Runnable reloadChapter;
    private boolean touchCandidate, multiplePointers, dragMoved, stoppedFling;
    private boolean onBackButton;
    private float startX, startY;

    public ReadingView(Context context, Book book, int initialChapter, int initialOffset, Listener listener) {
        this(context, book, initialChapter, initialOffset, listener, null);
    }

    public ReadingView(Context context, Book book, int initialChapter, int initialOffset,
                       Listener listener, String initialText) {
        this(context, book, initialChapter, initialOffset, listener, initialText, false);
    }

    ReadingView(Context context, Book book, int initialChapter, int initialOffset,
                Listener listener, String initialText, boolean localOnly) {
        super(context);
        this.book = book;
        this.localOnly = localOnly && book.isOnline();
        this.listener = listener;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        LinearLayout column = Ui.column(context);
        addView(column, new LayoutParams(Ui.MATCH, Ui.MATCH));
        header = Ui.row(context);
        footer = Ui.row(context);
        column.addView(header, Ui.MATCH, dp(28));
        header.setGravity(Gravity.CENTER_VERTICAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        body = new FrameLayout(context);
        column.addView(body, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1f));
        column.addView(footer, Ui.MATCH, dp(44));

        heading = info();
        heading.setSingleLine();
        heading.setEllipsize(TextUtils.TruncateAt.END);
        pageCount = info();
        percentage = info();
        clock = new TextClock(context);
        clock.setFormat12Hour("HH:mm");
        clock.setFormat24Hour("HH:mm");
        clock.setTextSize(11);
        battery = new BatteryIcon(context);
        back = Ui.text(context, "‹", 23, Ui.MUTED);
        back.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        back.setIncludeFontPadding(false);
        back.setContentDescription("返回书架");
        back.setOnClickListener(v -> listener.onReaderBack());
        back.setFocusable(true);
        header.addView(back, dp(23), Ui.MATCH);
        header.addView(heading, Ui.weight());
        autoSpeed = info();
        autoSpeed.setTextSize(13);
        autoSpeed.setText("自动阅读");
        autoSpeed.setGravity(Gravity.CENTER);
        autoSpeed.setOnClickListener(v -> listener.onAutoSpeed());
        composeBars();
        pages = new ReaderPages(context, book, highlight, new ReaderPages.Actions() {
            @Override public void menu() { ReadingView.this.listener.onPageTapped(); }
            @Override public boolean turn(int direction) { return turnPage(direction); }
            @Override public void pagesChanged() {
                if (!applying && !isScrolling() && displayed >= 0) {
                    anchor = pages.position();
                    report();
                }
            }
        });
        scroll = new ScrollChapters(context, book, highlight, loader, this::onScrollPosition,
                () -> completedOffset = -1);
        scroll.setLocalOnly(this.localOnly);
        scroll.setOnClickListener(v -> this.listener.onPageTapped());
        scroll.setVisibility(GONE);
        body.addView(scroll);
        body.addView(pages);
        loading = new ProgressBar(context);
        loading.setContentDescription("正在读取章节");
        body.addView(loading, new LayoutParams(dp(30), dp(30), Gravity.CENTER));
        retry = Ui.button(context, "重新读取本节", Ui.PALE, Ui.INK);
        retry.setVisibility(GONE);
        body.addView(retry, new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER));

        applyStyle(0xfff4f0e6, 0xff332f2b, Typeface.DEFAULT, 20, ReadingSettings.DEFAULT_MARGIN,
                ReadingSettings.DEFAULT_LINE_HEIGHT, mode, false);
        if (initialText == null) {
            load(initialChapter, initialOffset, -1, 0);
        } else {
            targetChapter = initialChapter;
            pendingRead = true;
            // Deliver after the host has installed the reader and its controls.
            int request = ++requestNumber;
            main.post(() -> {
                if (!closed && request == requestNumber)
                    showChapter(initialChapter, initialOffset, -1f, 0, initialText);
            });
        }
    }

    private TextView info() {
        return Ui.text(getContext(), "", 11, Ui.MUTED);
    }

    void setBackLabel(String label) { back.setContentDescription(label); }

    private void composeBars() {
        footer.removeAllViews();
        while (header.getChildCount() > 2) header.removeViewAt(2);
        boolean online = book.isOnline();
        LinearLayout bar;
        if (isScrolling() || online) {
            footer.setVisibility(isScrolling() && !autoRead ? GONE : VISIBLE);
            bar = header;
            bar.addView(percentage);
            if (autoRead) footer.addView(autoSpeed, Ui.MATCH, Ui.MATCH);
            else if (!isScrolling()) footer.addView(pageCount);
        } else {
            footer.setVisibility(VISIBLE);
            bar = footer;
            footer.addView(pageCount);
            Ui.gap(footer, 12);
            bar.addView(percentage);
            bar.addView(new View(getContext()), Ui.weight());
        }
        Ui.gap(bar, 12);
        bar.addView(clock);
        Ui.gap(bar, 6);
        bar.addView(battery, dp(19), dp(10));
    }

    private boolean isScrolling() { return mode == ReadingSettings.Flip.SCROLL; }

    void setAutoRead(boolean enabled, boolean finishOnLastPage) {
        if (autoRead == enabled) return;
        if (enabled && !isScrolling() && pages.hasLayout()) anchor = pages.pageStart();
        if (finishOnLastPage) {
            completedOffset = -1;
            // The last screen can start in an earlier chapter. Reuse its loaded final text.
            int last = book.chapterCount() - 1;
            sectionText = scroll.lastText();
            if (displayed != last) {
                displayed = targetChapter = last;
                heading.setText(book.chapterTitle(last));
                listener.onChapterChanged(last);
            }
            anchor = sectionText.length();
        }
        autoRead = enabled;
        scroll.setAutoRead(enabled);
        scroll.setOnClickListener(enabled ? null : v -> listener.onPageTapped());
        scroll.setClickable(!enabled);
        if (isScrolling()) composeBars();
    }

    int autoReadHeight() {
        return autoRead && !pendingRead && !applying && !closed && isScrolling()
                && !isLayoutRequested() && scroll.ready() ? scroll.getHeight() : 0;
    }

    boolean advanceAutoRead(int pixels, float fraction) {
        if (scroll.advance(pixels, fraction)) return true;
        if (reportMissingNeighbor()) return false;
        if (scroll.atBookEdge(1)) {
            completedOffset = scroll.lastText().length();
            report();
        }
        return false;
    }

    private boolean reportMissingNeighbor() {
        int missing = scroll.missingChapter();
        if (missing < 0) return false;
        reportReadError(missing, 0, -1, localOnly, scroll.boundaryFailure(missing));
        return true;
    }

    boolean reachedEnd() {
        return autoRead && !pendingRead && scroll.atBookEdge(1);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // A layout request is still marked pending inside onLayout.
        if (autoRead) post(listener::onAutoReadReady);
    }

    void hideIncompleteProgress() {
        percentage.setVisibility(GONE);
        pageCount.setVisibility(GONE);
    }

    public void applyStyle(int background, int foreground, Typeface typeface, float size,
                           int marginDp, float spacing, ReadingSettings.Flip flip, boolean leftNext) {
        boolean wasScroll = isScrolling();
        boolean newPaper = background != paper || getBackground() == null;
        paper = background;
        ink = foreground;
        font = typeface;
        sizeSp = size;
        side = dp(marginDp);
        lineSpacing = spacing;
        mode = flip;
        singleHand = leftNext;
        applying = true;
        if (wasScroll != isScrolling()) {
            if (!isScrolling()) completedOffset = -1;
            composeBars();
            pages.setVisibility(isScrolling() ? GONE : VISIBLE);
            scroll.setVisibility(isScrolling() ? VISIBLE : GONE);
        }
        if (newPaper && texture == null) setBackgroundColor(paper);
        int muted = Color.argb(155, Color.red(ink), Color.green(ink), Color.blue(ink));
        heading.setTextColor(muted);
        back.setTextColor(muted);
        pageCount.setTextColor(muted);
        autoSpeed.setTextColor(muted);
        percentage.setTextColor(muted);
        clock.setTextColor(muted);
        battery.tint(muted);
        header.setPadding(side, 0, side, 0);
        header.setTouchDelegate(new TouchDelegate(new Rect(side, 0, side + dp(48), dp(28)), back));
        footer.setPadding(side, 0, side, 0);
        retry.setTextColor(foreground);
        loading.setIndeterminateTintList(ColorStateList.valueOf(foreground));
        pages.style(paper, ink, font, sizeSp, side, lineSpacing, mode, doubleColumn);
        scroll.style(ink, font, sizeSp, side, lineSpacing);
        if (wasScroll != isScrolling() && displayed >= 0) {
            clearAheadCallbacks();
            if (isScrolling()) {
                scroll.show(displayed, sectionText, anchor);
            } else {
                scroll.clear();
                pages.show(displayed, sectionText, anchor, 0);
            }
            scheduleAheadAfterFrame();
        }
        applying = false;
        if (displayed >= 0) report();
    }

    public void setPaperTexture(PaperTexture texture) {
        if (this.texture == texture) return;
        this.texture = texture;
        updatePaper();
        pages.setPaperTexture(texture);
    }

    private void updatePaper() {
        if (texture == null) setBackgroundColor(paper);
        else setBackground(texture.drawable());
    }

    public void setDoubleColumn(boolean enabled) {
        if (doubleColumn == enabled) return;
        doubleColumn = enabled;
        pages.style(paper, ink, font, sizeSp, side, lineSpacing, mode, enabled);
    }

    public int navigationChapter() { return targetChapter; }

    void setHighlightColor(int color) {
        highlight.setColor(color);
        pages.invalidate();
        scroll.invalidate();
    }

    void setReadAloudState(ReadAloudState state, boolean follow) {
        if (closed) return;
        boolean active = state != null && state.isFor(book.id) && state.isActive();
        boolean preparing = active && state.phase == ReadAloudState.Phase.PREPARING;
        ReadAloudState next = active && !preparing && !state.sentence.isEmpty() ? state : null;
        if (highlight.set(next)) {
            pages.invalidate();
            scroll.invalidate();
        }

        // Keep the previous position across synthesis, but don't display the next sentence
        // until playback starts. Only advance from a sentence the reader is still looking at.
        ReadAloudState previous = lastSpoken;
        if (!follow || !active || state.phase == ReadAloudState.Phase.PAUSED) {
            lastSpoken = null;
            return;
        }
        if (preparing) return;
        lastSpoken = next;
        if (previous == null || next == null || previous == next || pendingRead || applying
                || !next.continuesAfter(previous)) return;
        if (isScrolling()) {
            if (!scroll.shows(previous)) return;
            if (scroll.follow(next)) return;
        } else {
            if (displayed != previous.chapter || !previous.matchesSentence(sectionText)
                    || !pages.shows(previous.sentenceStart())) return;
            if (next.chapter == displayed && (!next.matchesSentence(sectionText)
                    || pages.shows(next.sentenceStart()))) return;
        }
        goToOffset(next.chapter, next.sentenceStart());
    }

    public void goToChapter(int chapter) { goToPosition(chapter, 0f); }

    /** Moves the reading view to one exact original-text offset without touching read-aloud state. */
    public void goToOffset(int chapter, int offset) {
        if (closed || chapter < 0 || chapter >= book.chapterCount()) return;
        completedOffset = -1;
        int target = Math.max(0, offset);
        if (chapter == displayed && !pendingRead) {
            anchor = Math.min(target, sectionText.length());
            atBookEnd = displayed == book.chapterCount() - 1 && anchor == sectionText.length();
            if (isScrolling()) {
                scroll.show(chapter, sectionText, anchor);
                scheduleAheadAfterFrame();
            } else pages.seek(anchor);
            report();
        } else {
            load(chapter, target, -1, 0);
        }
    }

    /** Returns the currently visible chapter and first-line offset on the main thread. */
    public VisiblePosition visiblePosition() {
        if (closed || displayed < 0 || pendingRead || applying) return null;
        int offset;
        if (isScrolling()) {
            offset = scroll.firstVisibleOffset();
            if (offset < 0) return null;
        } else {
            if (!pages.hasLayout()) return null;
            offset = pages.pageStart();
        }
        SpeechSegmenter.Segment segment = SpeechSegmenter.firstAtOrAfter(
                sectionText, 0, offset, ReadAloudPreferences.selectedVoice(getContext()));
        return new VisiblePosition(displayed, offset, segment == null ? "" : segment.text);
    }

    public void retryChapter(int chapter, int offset, float fraction) {
        load(chapter, Math.max(0, offset), fraction, 0);
    }

    void setLocalOnly(boolean enabled) {
        if (closed || !book.isOnline() || localOnly == enabled) return;
        localOnly = enabled;
        clearAheadCallbacks();
        scroll.setLocalOnly(enabled);
        // Restart any pending chapter with the new policy, invalidating the previous result.
        if (reloadChapter != null && (pendingRead || displayed < 0)) reloadChapter.run();
        else scheduleAheadAfterFrame();
    }

    public void goToPosition(int chapter, float fraction) {
        if (closed || chapter < 0 || chapter >= book.chapterCount()) return;
        completedOffset = -1;
        lastSpoken = null;
        float target = Math.max(0f, Math.min(1f, fraction));
        if (chapter == displayed && !pendingRead) {
            anchor = Math.round(target * sectionText.length());
            atBookEnd = target == 1f && displayed == book.chapterCount() - 1;
            if (isScrolling()) {
                scroll.show(chapter, sectionText, anchor);
                scheduleAheadAfterFrame();
            } else pages.seek(anchor);
            report();
        } else {
            load(chapter, 0, target, 0);
        }
    }

    public boolean turnPage(int direction) {
        if (closed || direction == 0) return false;
        lastSpoken = null;
        if (pendingRead) return true;
        if (displayed < 0) return false;
        int step = direction < 0 ? -1 : 1;
        if (isScrolling()) {
            if (autoRead) {
                int dy = Math.max(1, scroll.getHeight() - dp(20));
                boolean moved = scroll.manualStep(step * dy);
                if (step > 0) return reportMissingNeighbor() || moved;
                if (moved) return true;
                if (scroll.atBookEdge(step)) return false;
            } else if (scroll.canScrollVertically(step)) {
                if (step < 0) completedOffset = -1;
                int dy = Math.max(1, scroll.getHeight() - dp(20));
                scroll.smoothScrollByReading(0, step * dy);
                return true;
            }
            if (scroll.atBookEdge(step)) return false;
        } else if (pages.turn(step)) {
            anchor = pages.position();
            flushPosition();
            return true;
        }
        int next = displayed + step;
        if (next < 0 || next >= book.chapterCount()) return false;
        int offset = step > 0 ? 0 : Integer.MAX_VALUE;
        IOException failure = book.isOnline() && !localOnly ? scroll.boundaryFailure(next) : null;
        if (failure != null && !OnlineBookStore.isChapterAvailable(getContext(), book, next)) {
            reportReadError(next, offset, -1, false, failure);
        } else {
            load(next, offset, -1, step);
        }
        return true;
    }

    private void load(int chapter, int offset, float fraction, int step) {
        if (closed || book.chapterCount() == 0) return;
        scroll.cancelMotionForNavigation();
        final int target = Math.max(0, Math.min(chapter, book.chapterCount() - 1));
        if (book.isOnline()) clearAheadCallbacks();
        final int request = ++requestNumber;
        targetChapter = target;
        pendingRead = true;
        if (cancelRead != null) cancelRead.run();
        flushPosition();
        loading.setVisibility(displayed < 0 ? VISIBLE : GONE);
        retry.setVisibility(GONE);
        reloadChapter = () -> load(target, offset, fraction, step);
        boolean offline = localOnly;
        BiConsumer<String, IOException> complete = (text, error) -> {
            if (closed || request != requestNumber) return;
            if (error == null) {
                showChapter(target, offset, fraction, step, text);
                return;
            }
            pendingRead = false;
            scroll.chapterFailed(target, error);
            loading.setVisibility(GONE);
            retry.setVisibility(displayed < 0 ? VISIBLE : GONE);
            retry.setOnClickListener(v -> load(target, offset, fraction, step));
            if (displayed >= 0) targetChapter = displayed;
            reportReadError(target, offset, fraction, offline, error);
        };
        if (book.isOnline()) {
            cancelRead = scroll.takePending(target, complete);
            scroll.pauseOnlineRequests(target);
            if (cancelRead != null) return;
        }
        Future<?> task = loader.submit(() -> {
            try {
                String text = offline ? book.readLocalText(target) : book.readChapter(target);
                main.post(() -> complete.accept(text, null));
            } catch (IOException error) {
                main.post(() -> complete.accept(null, error));
            }
        });
        cancelRead = () -> task.cancel(true);
    }

    private void reportReadError(int chapter, int offset, float fraction, boolean offline, IOException error) {
        if (offline) {
            listener.onReadError("听书时仅读取本机正文。" + error.getMessage());
            return;
        }
        String detail = error.getMessage() == null || error.getMessage().trim().isEmpty()
                ? "" : "\n" + error.getMessage();
        listener.onReadError(chapter, offset, fraction, book.isOnline()
                ? "本章尚未下载，请联网重试或换源。" + detail
                : "无法读取本节，请重试。" + detail);
    }

    private void showChapter(int target, int offset, float fraction, int step, String text) {
        reloadChapter = null;
        pendingRead = false;
        flushPosition();
        scroll.chapterLoaded(target);
        // Reopening at the saved end still lays out the first visible line of the last screen.
        completedOffset = displayed < 0 && isScrolling() && target == book.chapterCount() - 1
                && offset == text.length() && offset > 0 ? offset : -1;
        displayed = targetChapter = target;
        sectionText = text;
        anchor = fraction >= 0f ? Math.round(fraction * text.length()) : Math.max(0, Math.min(offset, text.length()));
        atBookEnd = target == book.chapterCount() - 1 && anchor == text.length();
        heading.setText(book.chapterTitle(target));
        applying = true;
        if (isScrolling()) scroll.show(target, sectionText, anchor);
        else pages.show(target, sectionText, anchor, step);
        applying = false;
        loading.setVisibility(GONE);
        listener.onChapterChanged(target);
        report();
        flushPosition();
        scheduleAheadAfterFrame();
    }

    private void onScrollPosition(int chapter, CharSequence text, int offset, boolean atEnd) {
        if (closed || applying || pendingRead || !isScrolling()) return;
        if (displayed != chapter) {
            flushPosition();
            displayed = targetChapter = chapter;
            sectionText = text.toString();
            heading.setText(book.chapterTitle(chapter));
            listener.onChapterChanged(chapter);
            scheduleAheadAfterFrame();
        }
        anchor = offset;
        atBookEnd = atEnd;
        report();
    }

    private boolean canReadAhead() {
        return !closed && !pendingRead && displayed >= 0 && book.isOnline() && isAttachedToWindow()
                && (!localOnly || isScrolling()) && isShown() && getWindowVisibility() == VISIBLE;
    }

    private void scheduleAheadAfterFrame() {
        if (!canReadAhead() || aheadFramePending) return;
        removeCallbacks(startAhead);
        aheadFramePending = true;
        getViewTreeObserver().addOnPreDrawListener(afterChapterLayout);
        invalidate();
    }

    private void clearFrameListener() {
        if (!aheadFramePending) return;
        aheadFramePending = false;
        getViewTreeObserver().removeOnPreDrawListener(afterChapterLayout);
    }

    private void startVisibleWindow() {
        if (!canReadAhead()) return;
        scroll.startOnlineWindow(displayed, isScrolling());
    }

    private void clearAheadCallbacks() {
        clearFrameListener();
        removeCallbacks(startAhead);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (book == null || !book.isOnline()) return;
        if (visible) scheduleAheadAfterFrame();
        else {
            clearAheadCallbacks();
            scroll.pauseOnlineRequests(-1);
        }
    }

    private void report() {
        if (closed || displayed < 0) return;
        float fraction = sectionText.length() == 0 ? 0 : anchor / (float) sectionText.length();
        boolean finished = isScrolling() ? atBookEnd || completedOffset >= 0 : pages.hasLayout()
                && displayed == book.chapterCount() - 1 && pages.pageIndex() == pages.pageCount() - 1;
        int progressChapter = displayed;
        if (finished) {
            progressChapter = book.chapterCount() - 1;
            fraction = 1f;
        }
        if (!isScrolling()) pageCount.setText((pages.pageIndex() + 1) + "/" + pages.pageCount());
        float progress = book.bookProgress(progressChapter, fraction);
        percentage.setText(String.format(Locale.getDefault(), "%.1f%%", progress * 100f));
        listener.onBookProgress(progress);
        if (!saveScheduled) {
            saveScheduled = true;
            main.postDelayed(save, 350);
        }
    }

    public void flushPosition() {
        main.removeCallbacks(save);
        saveScheduled = false;
        if (closed || displayed < 0) return;
        if (completedOffset >= 0) listener.onPosition(book.chapterCount() - 1, completedOffset);
        else listener.onPosition(displayed, anchor);
    }

    public void close() {
        if (closed) return;
        flushPosition();
        closed = true;
        if (cancelRead != null) cancelRead.run();
        loader.shutdownNow();
        clearAheadCallbacks();
        pages.stopAnimation();
        scroll.close();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (retry.getVisibility() == VISIBLE) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float x = event.getX() - getPaddingLeft();
            float y = event.getY() - getPaddingTop();
            onBackButton = x >= side && x < side + dp(48) && y >= 0 && y < header.getHeight();
            onAutoSpeed = autoRead && y >= footer.getTop() && y < footer.getBottom();
            touchCandidate = true;
            dragMoved = multiplePointers = stoppedFling = false;
            startX = event.getX();
            startY = event.getY();
        }
        if (onBackButton || onAutoSpeed) return super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_POINTER_DOWN) multiplePointers = true;
        float dx = event.getX() - startX, dy = event.getY() - startY;
        if (dx * dx + dy * dy > touchSlop * touchSlop) dragMoved = true;
        if (isScrolling()) {
            if (dragMoved) lastSpoken = null;
            super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_DOWN) stoppedFling = scroll.caughtFling();
        }
        if (action == MotionEvent.ACTION_CANCEL) touchCandidate = false;
        if (action == MotionEvent.ACTION_UP && touchCandidate && !multiplePointers && !stoppedFling) {
            boolean quick = event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout();
            if (!dragMoved && quick) {
                float x = event.getX() / Math.max(1, getWidth());
                if (x < 0.3f) turnPage(singleHand ? 1 : -1);
                else if (x > 0.7f) turnPage(1);
                else performClick();
            } else if (!isScrolling() && Math.abs(dx) > Math.max(dp(26), touchSlop * 2)
                    && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                turnPage(dx < 0 ? 1 : -1);
            } else if (isScrolling() && !autoRead && Math.abs(dy) > Math.max(dp(26), touchSlop * 2)
                    && Math.abs(dy) > Math.abs(dx) * 1.25f) {
                int direction = dy < 0 ? 1 : -1;
                if (!scroll.canScrollVertically(direction)) {
                    turnPage(direction);
                }
            }
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        if (!closed) listener.onPageTapped();
        return true;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Intent status = getContext().registerReceiver(batteryChanges, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        receiverRegistered = true;
        if (status != null) updateBattery(status);
        scheduleAheadAfterFrame();
    }

    @Override protected void onDetachedFromWindow() {
        clearAheadCallbacks();
        scroll.pauseOnlineRequests(-1);
        if (receiverRegistered) {
            getContext().unregisterReceiver(batteryChanges);
            receiverRegistered = false;
        }
        super.onDetachedFromWindow();
    }

    private void updateBattery(Intent status) {
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        battery.setLevel(scale > 0 && level >= 0 ? Math.round(100f * level / scale) : -1);
    }

    private int dp(int v) { return Ui.dp(getContext(), v); }
    private static final class BatteryIcon extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int level = -1;
        BatteryIcon(Context context) { super(context); }
        void tint(int color) { pen.setColor(color); invalidate(); }
        void setLevel(int value) {
            level = value;
            setContentDescription(value < 0 ? null : "电量 " + value + "%");
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float stroke = Math.max(1f, h / 10f);
            pen.setStyle(Paint.Style.STROKE); pen.setStrokeWidth(stroke);
            canvas.drawRoundRect(stroke, stroke, w - 3 * stroke, h - stroke, 2 * stroke, 2 * stroke, pen);
            pen.setStyle(Paint.Style.FILL);
            canvas.drawRect(w - 2 * stroke, h * .32f, w, h * .68f, pen);
            if (level > 0) {
                float x = (w - 7 * stroke) * Math.min(level, 100) / 100f;
                canvas.drawRect(3 * stroke, 3 * stroke, 3 * stroke + x, h - 3 * stroke, pen);
            }
        }
    }
}
