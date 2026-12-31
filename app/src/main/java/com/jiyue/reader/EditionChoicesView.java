package com.jiyue.reader;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

final class EditionChoicesView extends RadioGroup {
    private final ActionSheet sheet;
    private final ReadingSettings appearance;
    private final LatestChapters latest = LatestChapters.SHARED;
    private final List<NovelSearch.Hit> editions = new ArrayList<>();
    private final Runnable updateChapters = this::updateLabels;
    private SourceDisplayName names;
    private boolean candidates;

    EditionChoicesView(ActionSheet sheet, ReadingSettings appearance, Consumer<NovelSearch.Hit> onSelection) {
        super(sheet.getContext());
        this.sheet = sheet;
        this.appearance = appearance;
        setOrientation(LinearLayout.VERTICAL);
        setOnCheckedChangeListener((group, id) -> {
            NovelSearch.Hit chosen = selected();
            if (chosen != null) onSelection.accept(chosen);
        });
    }

    NovelSearch.Hit selected() {
        View choice = findViewById(getCheckedRadioButtonId());
        return choice == null ? null : (NovelSearch.Hit) choice.getTag();
    }

    String readLabel() {
        return readLabel(getContext(), selected());
    }

    static String readLabel(Context context, NovelSearch.Hit chosen) {
        try {
            return new Library(context).onShelf(NovelDownloader.stableBookId(chosen))
                    ? "继续阅读" : "直接阅读";
        } catch (IOException ignored) {
            return "直接阅读";
        }
    }

    void read(OnlineResultsView.ReadAction action) {
        action.read(selected(), new ArrayList<>(editions));
    }

    void showCandidates(List<NovelSearch.Hit> hits) {
        candidates = true;
        add(hits);
    }

    void confirmSelection() {
        NovelSearch.Hit chosen = selected();
        release();
        clearCheck();
        removeAllViews();
        editions.clear();
        candidates = false;
        add(Collections.singletonList(chosen));
    }

    void add(List<NovelSearch.Hit> hits) {
        int previousSize = editions.size();
        for (NovelSearch.Hit hit : hits) {
            if (editions.stream().anyMatch(previous -> previous.source.id.equals(hit.source.id)
                    && previous.url.equals(hit.url))) continue;
            editions.add(hit);
            addChoice(hit);
            if (latest.known(hit) == null) latest.subscribe(hit, updateChapters);
        }
        if (previousSize == editions.size()) return;
        if (names == null) names = SourceDisplayName.forHits(getContext(), editions);
        updateLabels();
        if (previousSize == 0 && !candidates) check(getChildAt(0).getId());
    }

    private void updateLabels() {
        for (int i = 0; i < editions.size(); i++) {
            NovelSearch.Hit hit = editions.get(i);
            RadioButton choice = (RadioButton) getChildAt(i);
            String label = latest.label(names, hit);
            if (candidates) {
                String author = hit.author.trim().isEmpty() ? "作者未知" : SourceDisplayName.message(hit.author);
                label = author + " · " + label;
            }
            if (!TextUtils.equals(choice.getText(), label)) choice.setText(sheet.labelWithDetail(label));
        }
    }

    private void addChoice(NovelSearch.Hit hit) {
        Context c = getContext();
        RadioButton choice = new RadioButton(c);
        choice.setId(View.generateViewId());
        choice.setTag(hit);
        choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        choice.setTextColor(appearance.panelText());
        choice.setTextSize(16);
        choice.setMinHeight(Ui.dp(c, 52));
        choice.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{sheet.accent(), appearance.panelInk(155)}));
        GradientDrawable selected = Ui.surface(c, (sheet.accent() & 0x00ffffff) | 0x11000000, 12);
        selected.setStroke(Ui.dp(c, 1), sheet.accent());
        StateListDrawable cards = new StateListDrawable();
        cards.addState(new int[]{android.R.attr.state_checked}, selected);
        cards.addState(new int[]{}, Ui.surface(c, appearance.panelInk(12), 12));
        choice.setBackground(new RippleDrawable(ColorStateList.valueOf(appearance.panelInk(25)), cards, null));
        choice.setPaddingRelative(Ui.dp(c, 8), Ui.dp(c, 9), Ui.dp(c, 12), Ui.dp(c, 9));
        RadioGroup.LayoutParams row = new RadioGroup.LayoutParams(Ui.MATCH, Ui.WRAP);
        if (getChildCount() > 0) row.topMargin = Ui.dp(c, 6);
        addView(choice, row);
    }

    void release() {
        for (NovelSearch.Hit hit : editions) latest.unsubscribe(hit, updateChapters);
    }
}
