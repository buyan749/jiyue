package com.jiyue.reader;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ScrollView;

/** 首页上的独立触摸层，展开时只覆盖当前组选项下方的内容。 */
final class DiscoverOptionsOverlay extends FrameLayout {
    final ReadingSettings appearance;
    private final ScrollView panel;
    private DiscoverOptionGroup anchor;
    private ValueAnimator animation;
    private int clippedTop;
    private boolean initialScroll;

    DiscoverOptionsOverlay(Context context, ReadingSettings appearance) {
        super(context);
        this.appearance = appearance;
        setVisibility(GONE);
        setOnClickListener(v -> dismiss());
        panel = new ScrollView(context) {
            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, height);
                if (clippedTop == 0 || getChildCount() == 0) return;
                // 即使全部选项能放进屏幕，也要为被遮住的首行留出可回滚的距离。
                int visible = getChildAt(0).getMeasuredHeight() - clippedTop;
                setMeasuredDimension(getMeasuredWidth(), Math.min(getMeasuredHeight(), Math.max(0, visible)));
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                if (initialScroll) {
                    initialScroll = false;
                    scrollTo(0, clippedTop);
                }
            }
        };
        GradientDrawable surface = Ui.surface(context, appearance.shelfBackground(), 0);
        int radius = Ui.dp(context, 12);
        surface.setCornerRadii(new float[]{0, 0, 0, 0, radius, radius, radius, radius});
        panel.setBackground(surface);
        panel.setElevation(Ui.dp(context, 4));
        panel.setClipToOutline(true);
        panel.setClickable(true);
        panel.setVerticalFadingEdgeEnabled(false);
        addView(panel, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    void show(DiscoverOptionGroup group) {
        if (getVisibility() == VISIBLE) return;
        anchor = group;
        Rect bounds = new Rect();
        group.getDrawingRect(bounds);
        ((FrameLayout) getParent()).offsetDescendantRectToMyCoords(group, bounds);
        // 分类区纵滚后，本组上沿可能已被标题栏遮住。
        ViewParent parent = group.getParent();
        while (parent instanceof View && !(parent instanceof ScrollView)) parent = parent.getParent();
        int top = parent instanceof ScrollView ? ((ScrollView) parent).getTop() : 0;
        LayoutParams params = (LayoutParams) panel.getLayoutParams();
        params.topMargin = Math.max(top, bounds.top);
        clippedTop = params.topMargin - bounds.top;
        initialScroll = true;
        panel.setLayoutParams(params);
        panel.addView(group.expandedCopy());
        setVisibility(VISIBLE);
        animatePanel(true);
    }

    boolean dismiss() {
        if (getVisibility() != VISIBLE) return false;
        if (anchor != null) {
            anchor = null;
            animatePanel(false);
        }
        return true;
    }

    void dismissIfAnchoredTo(View group) {
        if (anchor == group) dismiss();
    }

    void clear() {
        if (animation != null) {
            animation.removeAllListeners();
            animation.cancel();
            animation = null;
        }
        anchor = null;
        clippedTop = 0;
        initialScroll = false;
        setVisibility(GONE);
        panel.removeAllViews();
        panel.setClipBounds(null);
    }

    private void animatePanel(boolean opening) {
        float start = opening ? 0 : 1;
        if (animation != null) {
            start = (float) animation.getAnimatedValue();
            animation.removeAllListeners();
            animation.cancel();
        }
        animation = ValueAnimator.ofFloat(start, opening ? 1 : 0);
        animation.setDuration(opening ? 180 : 150);
        animation.addUpdateListener(value -> {
            int height = Math.round(panel.getHeight() * (float) value.getAnimatedValue());
            panel.setClipBounds(new Rect(0, 0, panel.getWidth(), height));
        });
        animation.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                animation = null;
                if (opening) panel.setClipBounds(null);
                else clear();
            }
        });
        animation.start();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return animation != null || super.onInterceptTouchEvent(event);
    }

    @Override protected void onDetachedFromWindow() {
        clear();
        super.onDetachedFromWindow();
    }
}
