package com.jiyue.reader;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class RankBoard {
    final String id;
    final String name;
    final List<RankFilter> filters;

    RankBoard(String id, String name, RankFilter... filters) {
        this.id = id;
        this.name = name;
        this.filters = Collections.unmodifiableList(Arrays.asList(filters.clone()));
    }
}
