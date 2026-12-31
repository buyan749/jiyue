package com.jiyue.reader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class DiscoverCache {
    private static final long MAX_BYTES = 100L * 1024 * 1024;
    private final File root;

    DiscoverCache(File cacheDir) {
        root = new File(cacheDir, "discover/v1");
    }

    private File file(String kind, String key) {
        byte[] hash;
        try {
            hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        StringBuilder name = new StringBuilder(kind);
        for (byte b : hash) name.append(Integer.toHexString(0x100 | (b & 255)).substring(1));
        return new File(root, name.toString());
    }

    private File listFile(RankQuery query) {
        String key = query.providerId + "/" + query.boardId + "/" + new JSONObject(new TreeMap<>(query.filters));
        return file("list-", key);
    }

    private static byte[] read(File file) throws IOException {
        if (!file.isFile() || file.length() > MAX_BYTES) return null;
        byte[] data = Files.readAllBytes(file.toPath());
        file.setLastModified(System.currentTimeMillis());
        return data;
    }

    private static JSONObject readJson(File file) throws IOException, JSONException {
        byte[] bytes = read(file);
        return bytes == null ? null : new JSONObject(new String(bytes, StandardCharsets.UTF_8));
    }

    private synchronized void write(File file, byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES || (!root.isDirectory() && !root.mkdirs())) return;
        File temp = File.createTempFile("discover-", ".tmp", root);
        try {
            Files.write(temp.toPath(), bytes);
            if (Thread.currentThread().isInterrupted()) return;
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            temp.delete();
        }
        File[] entries = root.listFiles();
        if (entries == null) return;
        long total = 0;
        for (File entry : entries) total += entry.length();
        if (total <= MAX_BYTES) return;
        Arrays.sort(entries, Comparator.comparingLong(File::lastModified));
        for (File entry : entries) {
            if (total <= MAX_BYTES) break;
            long bytesOnDisk = entry.length();
            if (!entry.equals(file) && entry.delete()) total -= bytesOnDisk;
        }
    }

    private void writeJson(File file, JSONObject value) throws IOException {
        write(file, value.toString().getBytes(StandardCharsets.UTF_8));
    }

    RankPage load(RankQuery query) {
        try {
            JSONObject data = readJson(listFile(query));
            if (data == null) return null;
            JSONArray rows = data.getJSONArray("books");
            List<RankBook> books = new ArrayList<>();
            for (int i = 0; i < rows.length(); i++) {
                RankBook book = decode(rows.getJSONObject(i));
                if (!book.providerId.equals(query.providerId)) return null;
                books.add(book);
            }
            List<RankFilter> filters = new ArrayList<>();
            JSONArray groups = data.getJSONArray("filters");
            for (int i = 0; i < groups.length(); i++) {
                JSONObject group = groups.getJSONObject(i);
                JSONArray items = group.getJSONArray("options");
                Map<String, String> options = new LinkedHashMap<>();
                for (int j = 0; j < items.length(); j++) {
                    JSONArray pair = items.getJSONArray(j);
                    options.put(pair.getString(0), pair.getString(1));
                }
                if (options.isEmpty()) return null;
                filters.add(new RankFilter(group.getString("id"), group.getString("name"), options));
            }
            String cursor = data.optString("cursor", null);
            if (books.isEmpty() && (!data.optBoolean("empty") || cursor != null)) return null;
            return new RankPage(books, cursor, filters);
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }

    void save(RankQuery query, RankPage page) {
        try {
            JSONArray rows = new JSONArray();
            for (RankBook book : page.books) rows.put(encode(book));
            JSONArray filters = new JSONArray();
            for (RankFilter filter : page.filters) {
                JSONArray options = new JSONArray();
                for (Map.Entry<String, String> option : filter.options.entrySet()) {
                    options.put(new JSONArray().put(option.getKey()).put(option.getValue()));
                }
                filters.put(new JSONObject().put("id", filter.id).put("name", filter.name)
                        .put("options", options));
            }
            writeJson(listFile(query), new JSONObject().put("books", rows)
                    .put("empty", page.books.isEmpty()).put("cursor", page.nextCursor).put("filters", filters));
        } catch (IOException | JSONException | RuntimeException ignored) {
            // 磁盘空间不足时仍可使用本次加载的列表。
        }
    }

    RankBook detail(RankBook book) {
        try {
            JSONObject value = readJson(file("book-", book.key()));
            if (value == null) return null;
            RankBook cached = decode(value);
            return book.key().equals(cached.key()) && !cached.author.isEmpty() && !cached.title.isEmpty()
                    ? book.merge(cached) : null;
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }

    void saveDetail(RankBook book) {
        try {
            writeJson(file("book-", book.key()), encode(book));
        } catch (IOException | JSONException | RuntimeException ignored) {
            // 详情仍可在当前会话中展示。
        }
    }

    byte[] cover(RankBook book) {
        try {
            return read(file("cover-", book.key()));
        } catch (IOException e) {
            return null;
        }
    }

    void saveCover(RankBook book, byte[] bytes) {
        try {
            write(file("cover-", book.key()), bytes);
        } catch (IOException ignored) {
            // 封面缓存是可选的。
        }
    }

    private static JSONObject encode(RankBook book) throws JSONException {
        return new JSONObject().put("provider", book.providerId).put("id", book.id)
                .put("url", book.url).put("rank", book.rank).put("title", book.title)
                .put("author", book.author).put("cover", book.cover).put("category", book.category)
                .put("status", book.status).put("wordCount", book.wordCount).put("intro", book.intro)
                .put("latest", book.latestChapter).put("updated", book.updateTime).put("score", book.score);
    }

    private static RankBook decode(JSONObject value) throws JSONException {
        String id = value.getString("id");
        int rank = value.getInt("rank");
        if (id.isEmpty() || rank <= 0) throw new JSONException("无效作品");
        return new RankBook(value.getString("provider"), id, value.getString("url"), rank,
                value.getString("title"), value.getString("author"), value.getString("cover"),
                value.getString("category"), value.getString("status"), value.getString("wordCount"),
                value.getString("intro"), value.getString("latest"), value.getString("updated"),
                value.getString("score"));
    }
}
