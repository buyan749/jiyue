package com.jiyue.reader;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

final class RankFilter {
    final String id;
    final String name;
    final Map<String, String> options;

    RankFilter(String id, String name, Map<String, String> options) {
        this.id = id;
        this.name = name;
        this.options = Collections.unmodifiableMap(new LinkedHashMap<>(options));
    }

    RankFilter(String id, String name, String... pairs) {
        this.id = id;
        this.name = name;
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            values.put(pairs[i], pairs[i + 1]);
        }
        options = Collections.unmodifiableMap(values);
    }
}
