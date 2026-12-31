package com.jiyue.reader;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class RankQuery {
    final String providerId;
    final String boardId;
    final Map<String, String> filters;

    RankQuery(String providerId, String boardId, Map<String, String> filters) {
        this.providerId = providerId;
        this.boardId = boardId;
        this.filters = Collections.unmodifiableMap(new LinkedHashMap<>(filters));
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof RankQuery)) return false;
        RankQuery query = (RankQuery) other;
        return providerId.equals(query.providerId) && boardId.equals(query.boardId)
                && filters.equals(query.filters);
    }

    @Override public int hashCode() {
        return Objects.hash(providerId, boardId, filters);
    }
}
