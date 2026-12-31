package com.jiyue.reader;

import android.widget.BaseAdapter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Only the visible result or source chooser requests missing chapter names. */
final class LatestChapters extends ResultFieldLoader {
    static final LatestChapters SHARED = new LatestChapters();

    private LatestChapters() { super("jiyue-latest-chapter", 3); }

    @Override String inline(NovelSearch.Hit hit) { return hit.latest; }

    @Override String fetch(NovelSearch.Hit hit) throws IOException {
        return NovelDownloader.latestChapter(new NovelSearch(), hit);
    }

    String detail(NovelSearch.Hit hit) {
        String title = known(hit);
        return "最新章节：" + (title == null ? "获取中…" : title.isEmpty() ? "暂未获取" : SourceDisplayName.message(title));
    }

    String label(SourceDisplayName names, NovelSearch.Hit hit) {
        return names.get(hit.source) + "\n" + detail(hit);
    }

    Runnable choices(ActionSheet sheet, List<NovelSearch.Hit> hits, int current, IntConsumer selected,
                     Runnable onDismiss) {
        List<String> labels = new ArrayList<>();
        sheet.choices(labels, current, selected);
        SourceDisplayName names = SourceDisplayName.forHits(sheet.getContext(), hits);
        Runnable update = () -> {
            labels.clear();
            for (int i = 0; i < hits.size(); i++) {
                NovelSearch.Hit hit = hits.get(i);
                labels.add(i == current ? names.get(hit.source) + "（当前）\n" + detail(hit) : label(names, hit));
            }
            ((BaseAdapter) sheet.getListView().getAdapter()).notifyDataSetChanged();
        };
        sheet.setOnDismissListener(dialog -> {
            for (NovelSearch.Hit hit : hits) unsubscribe(hit, update);
            if (onDismiss != null) onDismiss.run();
        });
        Runnable refresh = () -> {
            update.run();
            for (NovelSearch.Hit hit : hits) if (known(hit) == null) subscribe(hit, update);
        };
        refresh.run();
        return refresh;
    }
}
