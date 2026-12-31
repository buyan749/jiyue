package com.jiyue.reader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class RankPage {
    final List<RankBook> books;
    final String nextCursor;
    final List<RankFilter> filters;

    RankPage(List<RankBook> books, String nextCursor, List<RankFilter> filters) {
        this.books = Collections.unmodifiableList(new ArrayList<>(books));
        this.nextCursor = nextCursor;
        this.filters = Collections.unmodifiableList(new ArrayList<>(filters));
    }
}
