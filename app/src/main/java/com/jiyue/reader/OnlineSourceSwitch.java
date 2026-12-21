package com.jiyue.reader;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Persists the editions returned with an online result and prepares a verified source switch. */
final class OnlineSourceSwitch {
    static final class CandidateBook {
        final Book book;
        final List<Integer> matchingChapters;

        CandidateBook(Book book, List<Integer> matchingChapters) {
            this.book = book;
            this.matchingChapters = matchingChapters;
        }
    }

    private OnlineSourceSwitch() {}

    static void saveCandidates(Book book, List<NovelSearch.Hit> candidates) throws IOException {
        File directory = book.directory();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法保存备用书源。");
        JSONArray array = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (NovelSearch.Hit hit : candidates) {
            if (!seen.add(stableIdentity(hit))) continue;
            try { array.put(encode(hit)); }
            catch (JSONException e) { throw new IOException("备用书源信息无效。", e); }
        }
        File target = new File(directory, "alternates.json");
        File temp = File.createTempFile("alternates-", ".tmp", directory);
        try {
            Files.write(temp.toPath(), array.toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException noAtomicMove) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { if (temp.exists()) temp.delete(); }
    }

    static final class Editions {
        final NovelSearch.Hit current;
        final List<NovelSearch.Hit> alternatives = new ArrayList<>();
        final List<NovelSearch.Source> unsearched = new ArrayList<>();

        Editions(Book book) {
            this(book, null);
        }

        Editions(Book book, List<NovelSearch.Source> sources) {
            NovelSearch.Hit stored = currentEdition(book);
            current = configured(stored, sources);
            Set<String> represented = new HashSet<>();
            if (current != null) represented.add(current.source.id);
            for (NovelSearch.Hit hit : allCandidates(book, stored)) {
                if (sameEdition(book, hit)) continue;
                NovelSearch.Hit available = configured(hit, sources);
                if (available == null || !available.source.enabled) continue;
                alternatives.add(available);
                represented.add(available.source.id);
            }
            if (sources != null) for (NovelSearch.Source source : sources) {
                if (source.enabled && !represented.contains(source.id)) unsearched.add(source);
            }
        }

        private static NovelSearch.Hit configured(NovelSearch.Hit hit, List<NovelSearch.Source> sources) {
            if (hit == null || sources == null) return hit;
            for (NovelSearch.Source source : sources) {
                if (!source.id.equals(hit.source.id)) continue;
                try {
                    String url = NovelDownloader.rebase(hit.url, hit.source.baseUrl, source.baseUrl);
                    return new NovelSearch.Hit(source, hit.title, hit.author, url, hit.latest, hit.intro,
                            hit.category, hit.status, hit.coverUrl, hit.wordCount);
                } catch (IOException ignored) { return null; }
            }
            return null;
        }

        void discover(String title, Consumer<NovelSearch.Hit> found) throws IOException {
            String wanted = normalize(title);
            String author = current == null ? "" : normalize(current.author);
            Set<String> seen = new HashSet<>();
            for (NovelSearch.Hit hit : alternatives) seen.add(hit.source.id);
            Set<NovelSearch.Hit> checked = new HashSet<>();
            Consumer<NovelSearch.Report> collect = report -> {
                for (NovelSearch.Hit hit : report.hits) {
                    if (seen.contains(hit.source.id) || !checked.add(hit) || !wanted.equals(normalize(hit.title))) continue;
                    if (!author.isEmpty() && !hit.author.isEmpty() && !author.equals(normalize(hit.author))) continue;
                    seen.add(hit.source.id);
                    found.accept(hit);
                }
            };
            collect.accept(new NovelSearch().aggregate(unsearched, title, collect));
        }
    }

    static List<NovelSearch.Hit> allCandidates(Book book) {
        return allCandidates(book, currentEdition(book));
    }

    private static List<NovelSearch.Hit> allCandidates(Book book, NovelSearch.Hit current) {
        File file = new File(book.directory(), "alternates.json");
        java.util.LinkedHashMap<String, NovelSearch.Hit> unique = new java.util.LinkedHashMap<>();
        if (file.isFile()) try {
            JSONArray array = new JSONArray(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                JSONObject value = array.optJSONObject(i);
                if (value == null) continue;
                try {
                    NovelSearch.Hit hit = decode(value);
                    unique.putIfAbsent(stableIdentity(hit), hit);
                }
                catch (JSONException ignored) { /* Keep other valid editions. */ }
            }
        } catch (IOException | JSONException ignored) { /* Recover the current edition below. */ }
        if (current != null) unique.remove(stableIdentity(current));
        List<NovelSearch.Hit> result = new ArrayList<>(unique.values());
        if (current != null) result.add(0, current);
        return result;
    }

    static CandidateBook inspect(Context context, Book current, int currentChapter,
                                 NovelSearch.Hit candidate) throws IOException {
        String id = NovelDownloader.stableBookId(candidate);
        Book next = NovelDownloader.prepareOnlineAt(context, candidate, id);
        return new CandidateBook(next, matchingChapters(next, current.chapterTitle(currentChapter)));
    }

    static List<NovelSearch.Hit> initialCandidates(NovelSearch.Hit current, List<NovelSearch.Hit> editions) {
        java.util.LinkedHashMap<String, NovelSearch.Hit> unique = new java.util.LinkedHashMap<>();
        String currentId = stableIdentity(current);
        for (NovelSearch.Hit hit : editions) {
            String id = stableIdentity(hit);
            if (!id.equals(currentId)) unique.putIfAbsent(id, hit);
        }
        return new ArrayList<>(unique.values());
    }

    static List<Integer> matchingChapters(Book book, String title) {
        String wanted = normalize(title);
        List<Integer> matches = new ArrayList<>();
        if (!wanted.isEmpty()) {
            for (int i = 0; i < book.chapterCount(); i++) {
                if (wanted.equals(normalize(book.chapterTitle(i)))) matches.add(i);
            }
        }
        return matches;
    }

    static ReadingStart verify(Book original, CandidateBook candidate, int chapter,
                               int oldOffset, float fraction) throws IOException {
        return verify(original, candidate, chapter, oldOffset, fraction, Collections.emptyList());
    }

    static ReadingStart verify(Book original, CandidateBook candidate, int chapter,
                               int oldOffset, float fraction, List<NovelSearch.Hit> alternatives) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (chapter < 0 || chapter >= candidate.book.chapterCount()) throw new IOException("目录中没有这一章。");
        String body = candidate.book.readChapter(chapter);
        if (body == null || body.trim().isEmpty()) throw new IOException("所选书源没有返回本章正文。");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        List<NovelSearch.Hit> candidates = allCandidates(original);
        candidates.addAll(alternatives);
        saveCandidates(candidate.book, candidates);
        int offset = fraction >= 0f ? Math.round(body.length() * Math.min(1f, fraction))
                : Math.max(0, Math.min(body.length(), oldOffset));
        return new ReadingStart(candidate.book, chapter, offset, body);
    }

    private static boolean sameEdition(Book book, NovelSearch.Hit hit) {
        try { return book.id.equals(NovelDownloader.stableBookId(hit)); }
        catch (IOException ignored) { return false; }
    }

    private static NovelSearch.Hit currentEdition(Book book) {
        try {
            JSONObject value = new JSONObject(new String(Files.readAllBytes(
                    new File(book.directory(), "online.json").toPath()), StandardCharsets.UTF_8));
            JSONObject rule = value.optJSONObject("rule");
            if (rule == null) return null;
            NovelSearch.Source source = new NovelSearch.Source(rule, value.optString("sourceId"),
                    value.optString("sourceName"), rule.optString("url"), value.optString("sourceBase"), true);
            return new NovelSearch.Hit(source, value.optString("title"), value.optString("author"),
                    value.optString("bookUrl"), value.optString("latest"), value.optString("intro"),
                    value.optString("category"), value.optString("status"), value.optString("cover"),
                    value.optString("wordCount"));
        } catch (IOException | JSONException ignored) { return null; }
    }

    static String stableIdentity(NovelSearch.Hit hit) {
        try { return NovelDownloader.stableBookId(hit); }
        catch (IOException ignored) { return hit.source.id + "\n" + hit.url; }
    }

    private static String normalize(String title) {
        return Normalizer.normalize(title == null ? "" : title.trim(), Normalizer.Form.NFKC)
                .replaceAll("[\\s\\p{Z}]+", "").toLowerCase(Locale.ROOT);
    }

    private static JSONObject encode(NovelSearch.Hit hit) throws JSONException {
        return new JSONObject().put("rule", hit.source.rule).put("sourceId", hit.source.id)
                .put("sourceName", hit.source.name).put("baseUrl", hit.source.baseUrl)
                .put("title", hit.title).put("author", hit.author).put("url", hit.url)
                .put("latest", hit.latest).put("intro", hit.intro).put("category", hit.category)
                .put("status", hit.status).put("cover", hit.coverUrl).put("wordCount", hit.wordCount);
    }

    private static NovelSearch.Hit decode(JSONObject value) throws JSONException {
        JSONObject rule = value.optJSONObject("rule");
        if (rule == null) throw new JSONException("missing source rule");
        NovelSearch.Source source = new NovelSearch.Source(rule, value.optString("sourceId"),
                value.optString("sourceName"), rule.optString("url"), value.optString("baseUrl"), true);
        return new NovelSearch.Hit(source, value.optString("title"), value.optString("author"),
                value.optString("url"), value.optString("latest"), value.optString("intro"),
                value.optString("category"), value.optString("status"), value.optString("cover"),
                value.optString("wordCount"));
    }

}
