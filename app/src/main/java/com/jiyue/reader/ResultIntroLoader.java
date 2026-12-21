package com.jiyue.reader;

import java.io.IOException;
import java.util.List;

final class ResultIntroLoader extends ResultFieldLoader {
    static final int CONCURRENCY = 2;
    static final ResultIntroLoader SHARED = new ResultIntroLoader();

    private ResultIntroLoader() { super("jiyue-result-intro", CONCURRENCY); }

    @Override String inline(NovelSearch.Hit hit) { return hit.intro; }

    @Override String fetch(NovelSearch.Hit hit) throws IOException {
        return new NovelSearch().resultIntro(hit);
    }

    // Prefer an available synopsis from any edition, then try the first unexamined edition.
    NovelSearch.Hit selectEdition(List<NovelSearch.Hit> editions) {
        NovelSearch.Hit untried = null;
        for (NovelSearch.Hit hit : editions) {
            String intro = known(hit);
            if (intro != null && !intro.isEmpty()) return hit;
            if (intro == null && untried == null) untried = hit;
        }
        return untried;
    }
}
