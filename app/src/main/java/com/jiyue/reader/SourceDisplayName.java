package com.jiyue.reader;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** 只用于阅读、搜索和选源界面。书源配置与管理页仍使用原名称。 */
final class SourceDisplayName {
    private static final Pattern ADDRESS = Pattern.compile(
            "(?i)(?:(?:https?|ftp)://|//)[^\\s\\p{Z}（）()【】\\[\\]，。；、<>]+"
                    + "|(?:[a-z0-9_-]+\\.)+[a-z]{2,}(?::[0-9]+)?(?:/[^\\s\\p{Z}（）()【】\\[\\]，。；、<>]*)?"
                    + "|(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?::[0-9]+)?");
    private final Map<String, String> labels = new HashMap<>();

    SourceDisplayName(List<NovelSearch.Source> sources) {
        Map<String, String> byId = new TreeMap<>();
        for (NovelSearch.Source source : sources) {
            byId.put(source.id, clean(source.name));
        }
        Map<String, Integer> counts = new HashMap<>();
        for (String name : byId.values()) counts.put(name, counts.getOrDefault(name, 0) + 1);
        Map<String, Integer> numbers = new HashMap<>();
        for (Map.Entry<String, String> item : byId.entrySet()) {
            String name = item.getValue();
            String label = name;
            if (name.isEmpty() || counts.get(name) > 1) {
                String base = name.isEmpty() ? "书源" : name;
                int index = numbers.getOrDefault(base, 0);
                do {
                    label = base + " " + ++index;
                } while (counts.containsKey(label));
                numbers.put(base, index);
            }
            labels.put(item.getKey(), label);
        }
    }

    static SourceDisplayName forHits(Context context, List<NovelSearch.Hit> hits) {
        return forResults(context, hits, Collections.emptyList());
    }

    static SourceDisplayName forResults(Context context, List<NovelSearch.Hit> hits,
                                        List<NovelSearch.SourceState> states) {
        List<NovelSearch.Source> sources = new ArrayList<>();
        try {
            sources.addAll(NovelSearch.loadSources(context));
        } catch (RuntimeException ignored) {
            // 本地已保存的书源仍可使用。
        }
        for (NovelSearch.SourceState state : states) {
            if (sources.stream().noneMatch(source -> source.id.equals(state.source.id))) sources.add(state.source);
        }
        for (NovelSearch.Hit hit : hits) {
            if (sources.stream().noneMatch(source -> source.id.equals(hit.source.id))) sources.add(hit.source);
        }
        return new SourceDisplayName(sources);
    }

    static String of(Context context, NovelSearch.Hit hit) {
        return forHits(context, Collections.singletonList(hit)).get(hit.source);
    }

    String get(NovelSearch.Source source) {
        String label = labels.get(source.id);
        if (label != null) return label;
        String name = clean(source.name);
        return name.isEmpty() ? "书源" : name;
    }

    static String clean(String input) {
        return ADDRESS.matcher(input).replaceAll("")
                .replaceAll("[（(【\\[]\\s*[）)】\\]]", "")
                .replaceAll("^[\\s·|:：/—-]+|[\\s·|:：/—-]+$", "").trim();
    }

    static String message(String input) {
        return ADDRESS.matcher(input).replaceAll("站点地址");
    }
}
