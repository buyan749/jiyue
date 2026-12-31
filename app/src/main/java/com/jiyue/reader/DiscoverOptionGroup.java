package com.jiyue.reader;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.List;
import java.util.function.IntConsumer;

final class DiscoverOptionGroup extends ViewGroup {
    private final ReadingSettings appearance;
    private final DiscoverOptionsOverlay overlay;
    private final String name;
    private final List<String> labels;
    private final int selected;
    private final IntConsumer change;
    private final boolean expanded;
    private final ImageView arrow;
    private final int[] rows, offsets;
    private int rowHeight;

    DiscoverOptionGroup(DiscoverOptionsOverlay overlay, String name, List<String> labels,
                        int selected, IntConsumer change) {
        this(overlay, name, labels, selected, change, false);
    }

    private DiscoverOptionGroup(DiscoverOptionsOverlay overlay, String name, List<String> labels,
                                int selected, IntConsumer change, boolean expanded) {
        super(overlay.getContext());
        this.appearance = overlay.appearance;
        this.overlay = overlay;
        this.name = name;
        this.labels = labels;
        this.selected = selected;
        this.change = change;
        this.expanded = expanded;
        int padding = Ui.dp(getContext(), 8);
        setPadding(padding, 0, padding, 0);
        rows = new int[labels.size()];
        offsets = new int[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            int index = i;
            TextView option = tab(getContext(), appearance, labels.get(i), i == selected, () -> {
                if (expanded) overlay.dismiss();
                if (index != selected) change.accept(index);
            });
            option.setSingleLine();
            option.setEllipsize(TextUtils.TruncateAt.END);
            option.setContentDescription(name + "，" + labels.get(i));
            addView(option);
        }
        arrow = new ImageView(getContext());
        arrow.setImageResource(R.drawable.sheet_next);
        arrow.setColorFilter(appearance.panelInk(190));
        arrow.setRotation(expanded ? -90 : 90);
        arrow.setContentDescription((expanded ? "收起" : "展开") + name);
        arrow.setFocusable(true);
        arrow.setOnClickListener(v -> {
            if (expanded) overlay.dismiss();
            else overlay.show(this);
        });
        addView(arrow);
    }

    static TextView tab(Context context, ReadingSettings appearance, String label, boolean selected, Runnable action) {
        TextView tab = Ui.text(context, label, 15, selected ? Ui.accent(appearance) : appearance.panelInk(190));
        tab.setGravity(Gravity.CENTER);
        tab.setMinimumHeight(Ui.dp(context, 44));
        Ui.pad(tab, 10, 4);
        tab.setSelected(selected);
        if (selected) Ui.bold(tab);
        if (action != null) {
            tab.setFocusable(true);
            tab.setOnClickListener(v -> action.run());
        }
        return tab;
    }

    DiscoverOptionGroup expandedCopy() {
        return new DiscoverOptionGroup(overlay, name, labels, selected, change, true);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int available = Math.max(0, width - getPaddingLeft() - getPaddingRight());
        int height = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int limit = MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST);
        rowHeight = Ui.dp(getContext(), 44);
        for (int i = 0; i < labels.size(); i++) {
            View option = getChildAt(i);
            option.measure(limit, height);
            rowHeight = Math.max(rowHeight, option.getMeasuredHeight());
        }
        int arrowWidth = Math.min(Ui.dp(getContext(), 44), available / 2);
        arrow.measure(MeasureSpec.makeMeasureSpec(arrowWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY));

        int count = arrange(available, 0);
        if (count > 2) {
            count = arrange(available, arrowWidth);
            if (!expanded) {
                keepSelected(available - arrowWidth, height);
                count = 2;
            }
        }
        setMeasuredDimension(width, count * rowHeight);
    }

    // 首次按完整宽度排版，确实溢出时才在第二行给箭头留位。
    private int arrange(int available, int arrowWidth) {
        int row = 0;
        int used = 0;
        for (int i = 0; i < labels.size(); i++) {
            int width = getChildAt(i).getMeasuredWidth();
            int limit = row == 1 ? available - arrowWidth : available;
            if (used + width > limit) {
                row++;
                used = 0;
                if (row == 1 && width > available - arrowWidth) row++;
            }
            rows[i] = row;
            offsets[i] = used;
            used += width;
        }
        return row + 1;
    }

    private void keepSelected(int width, int heightSpec) {
        if (selected < 0 || rows[selected] < 2) return;
        View option = getChildAt(selected);
        if (option.getMeasuredWidth() > width) {
            option.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), heightSpec);
        }
        int end = width - option.getMeasuredWidth();
        int used = 0;
        for (int i = 0; i < selected; i++) {
            if (rows[i] != 1) continue;
            int right = offsets[i] + getChildAt(i).getMeasuredWidth();
            if (right <= end) used = right;
            else rows[i] = 2;
        }
        rows[selected] = 1;
        offsets[selected] = used;
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        boolean overflow = false;
        for (int i = 0; i < labels.size(); i++) {
            View option = getChildAt(i);
            if (rows[i] >= 2) overflow = true;
            boolean visible = expanded || rows[i] < 2;
            option.setVisibility(visible ? VISIBLE : INVISIBLE);
            int x = getPaddingLeft() + offsets[i];
            int y = rows[i] * rowHeight;
            option.layout(x, y, x + option.getMeasuredWidth(), y + rowHeight);
        }
        arrow.setVisibility(overflow || expanded ? VISIBLE : INVISIBLE);
        int end = right - left - getPaddingRight();
        arrow.layout(end - arrow.getMeasuredWidth(), rowHeight, end, 2 * rowHeight);
    }
}
