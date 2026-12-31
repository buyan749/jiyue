package com.jiyue.reader;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

abstract class SiteRank implements RankProvider {
    final String host;
    final String base;
    final RankHttp http;

    SiteRank(String host, RankHttp http) {
        this.host = host;
        this.base = "https://" + host;
        this.http = http;
    }

    abstract String bookPath(String id);
    abstract RankBook detail(RankBook book, Document doc) throws IOException;
    abstract String image(String url);

    @Override public final byte[] loadCover(RankBook book) throws IOException {
        String url = image(book.cover);
        if (!id().equals(book.providerId) || url.isEmpty()) throw new IOException("封面地址无效");
        return http.read(url, URI.create(url).getHost(), null);
    }

    @Override public final RankBook loadDetail(RankBook book) throws IOException {
        if (!id().equals(book.providerId) || !book.id.matches("[0-9]+")
                || !book.url.equals(base + bookPath(book.id))) {
            throw new IOException("作品地址无效");
        }
        RankBook result = detail(book, http.html(book.url, host));
        if (result.title.isEmpty() || result.author.isEmpty()) throw new IOException("作品详情无法识别");
        return result;
    }

    RankBoard board(RankQuery query) throws IOException {
        for (RankBoard board : catalog()) {
            if (id().equals(query.providerId) && board.id.equals(query.boardId)) return board;
        }
        throw new IOException("榜单不存在");
    }

    String option(RankQuery query, RankFilter filter) throws IOException {
        String value = query.filters.getOrDefault(filter.id, filter.options.keySet().iterator().next());
        if (!filter.options.containsKey(value)) throw new IOException("榜单筛选项无效");
        return value;
    }

    RankPage page(List<RankBook> books, String cursor, List<RankFilter> filters) throws IOException {
        if (books.isEmpty()) throw new IOException("未识别到榜单作品");
        return new RankPage(books, cursor, filters);
    }

    static void firstPage(String cursor) throws IOException {
        if (cursor != null && !cursor.isEmpty()) throw new IOException("此榜单没有更多作品");
    }

    String bookId(Element link, Pattern path) {
        if (link == null) return "";
        try {
            URI uri = URI.create(link.absUrl("href"));
            if (!host.equalsIgnoreCase(uri.getHost()) || uri.getRawUserInfo() != null
                    || uri.getPort() != -1) return "";
            Matcher match = path.matcher(uri.getRawPath()
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
            return match.matches() ? match.group(1) : "";
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    static String text(Element parent, String selector) {
        Element element = parent.selectFirst(selector);
        return element == null ? "" : element.text().trim();
    }

    static String attr(Element parent, String selector, String name) {
        Element element = parent.selectFirst(selector);
        return element == null ? "" : element.attr(name).trim();
    }

    static int rank(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String cover(String url, String... hosts) {
        if (url.startsWith("//")) url = "https:" + url;
        if (url.startsWith("http://")) url = "https://" + url.substring(7);
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null) return "";
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            for (String allowed : hosts) {
                if (host.equals(allowed)) return RankHttp.safeUrl(url, allowed);
            }
        } catch (IllegalArgumentException | IOException ignored) {
            // 图片不可用时仍保留该作品。
        }
        return "";
    }

    static String meta(Document doc, String key) {
        return attr(doc, "meta[property=" + key + "], meta[name=" + key + "]", "content");
    }

    static String field(JSONObject object, String key) {
        return object.isNull(key) ? "" : object.optString(key).trim();
    }

    static RankBook novelDetail(RankBook book, Document doc, String words, String intro, String image)
            throws IOException {
        String title = meta(doc, "og:novel:book_name");
        String author = meta(doc, "og:novel:author");
        if (title.isEmpty() || author.isEmpty()) throw new IOException("作品详情无法识别");
        return book.withDetail(title, author, image, meta(doc, "og:novel:category"),
                meta(doc, "og:novel:status"), words, intro,
                meta(doc, "og:novel:latest_chapter_name"), meta(doc, "og:novel:update_time"));
    }
}
