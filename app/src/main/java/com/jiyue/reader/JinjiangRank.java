package com.jiyue.reader;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class JinjiangRank extends SiteRank {
    private static final Pattern BOOK = Pattern.compile("/onebook\\.php\\?novelid=([0-9]+)");
    private static final Pattern ROW = Pattern.compile("<tr\\b[^>]*>[^<]*<td\\b[^>]*>.*?</tr>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final RankFilter CHANNEL = new RankFilter("channel", "频道",
            "0", "言情", "1", "纯爱衍生");
    private static final RankFilter MONTH = new RankFilter("channel", "频道",
            "0", "言情", "1", "纯爱", "original", "原创", "derivative", "衍生/轻小说",
            "nocp", "无CP+", "baihe", "百合");

    JinjiangRank() { this(new RankHttp()); }
    JinjiangRank(RankHttp http) { super("www.jjwxc.net", http); }

    @Override public String id() { return "jjwxc"; }
    @Override public String name() { return "晋江文学城"; }
    @Override String bookPath(String id) { return "/onebook.php?novelid=" + id; }

    @Override public List<RankBoard> catalog() {
        return Arrays.asList(new RankBoard("5", "月榜", MONTH),
                new RankBoard("4", "季榜", CHANNEL), new RankBoard("6", "半年榜", CHANNEL),
                new RankBoard("7", "总分榜", CHANNEL), new RankBoard("8", "字数榜", CHANNEL),
                new RankBoard("1", "免费强推", CHANNEL), new RankBoard("2", "VIP强推", CHANNEL),
                new RankBoard("3", "新晋作者", CHANNEL), new RankBoard("9", "长生殿", CHANNEL),
                new RankBoard("12", "收入金榜", CHANNEL), new RankBoard("13", "霸王票总榜", CHANNEL),
                new RankBoard("15", "勤奋指数", CHANNEL),
                new RankBoard("16", "完结金榜", CHANNEL), new RankBoard("17", "新手金榜", CHANNEL),
                new RankBoard("18", "栽培月榜", CHANNEL), new RankBoard("19", "驻站", CHANNEL),
                new RankBoard("20", "完结高分", CHANNEL), new RankBoard("21", "千字金榜", CHANNEL),
                new RankBoard("22", "完结全订榜", CHANNEL));
    }

    @Override public RankPage loadPage(RankQuery query, String cursor) throws IOException {
        firstPage(cursor);
        RankBoard board = board(query);
        String channel = option(query, board.filters.get(0));
        if (board.id.equals("5") && !channel.matches("[01]")) {
            return mobileMonth(MONTH.options.get(channel));
        }
        String url = base + "/topten.php?orderstr=" + board.id + "&t=" + channel;
        String html = http.jinjiangList(url);
        List<RankBook> books = new ArrayList<>();
        // 大榜单逐行解析，避免同时构建数千个长文案的 DOM。
        Matcher rows = ROW.matcher(html);
        while (rows.find()) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消榜单请求");
            String row = rows.group();
            if (!row.contains("onebook.php?novelid=")) continue;
            Document doc = Jsoup.parse("<table>" + row + "</table>", url);
            Element link = doc.selectFirst("a[href*=onebook.php]");
            String id = bookId(link, BOOK);
            if (id.isEmpty()) continue;
            Elements cells = link.closest("tr").children();
            if (cells.size() < 4 || cells.get(0).hasAttr("colspan")) continue;
            boolean recommended = cells.get(0).selectFirst("a[href*=onebook.php]") != null;
            int rank = recommended ? books.size() + 1 : rank(cells.get(0).text());
            if (rank <= 0) continue;
            String title = link.attr("title").trim();
            if (title.isEmpty()) title = link.text();
            String words = cells.size() > 5 ? cells.get(5).text().trim() : "";
            String score = cells.size() > 6 ? cells.get(6).text().trim() : "";
            int category = recommended ? 2 : 3;
            if (cells.size() <= category + 1) continue;
            books.add(new RankBook(id(), id, base + bookPath(id), rank, title,
                    text(doc, "a[href*=oneauthor.php]"), "", cells.get(category).text(),
                    cells.get(category + 1).text(), words.isEmpty() ? "" : words + "字",
                    Jsoup.parseBodyFragment(link.attr("rel")).text(), "", "", score));
        }
        return page(books, null, board.filters);
    }

    private RankPage mobileMonth(String channel) throws IOException {
        String mobile = "m.jjwxc.net";
        Document doc = http.html("https://" + mobile + "/rank/naturalmore/5", mobile);
        List<RankBook> books = new ArrayList<>();
        for (Element section : doc.select(".halfcol")) {
            if (!text(section, ".listtitle").equals("【" + channel + "排行】")) continue;
            for (Element link : section.select("li a[href^=/book2/]")) {
                String id = link.attr("href").substring("/book2/".length());
                if (!id.matches("[0-9]+")) continue;
                books.add(new RankBook(id(), id, base + bookPath(id), books.size() + 1, link.text(),
                        "", "", "", "", "", "", "", "", ""));
            }
        }
        return page(books, null, Arrays.asList(MONTH));
    }

    @Override RankBook detail(RankBook book, Document doc) throws IOException {
        String title = text(doc, "[itemprop=name]");
        String author = text(doc, "[itemprop=author]");
        if (title.isEmpty() || author.isEmpty()) throw new IOException("晋江作品详情无法识别");
        String image = image(attr(doc, "[itemprop=image]", "src"));
        return book.withDetail(title, author, image, text(doc, "[itemprop=genre]"),
                text(doc, "[itemprop=updataStatus]"), text(doc, "[itemprop=wordCount]"),
                text(doc, "#novelintro"), text(doc, "[itemprop~=newestChapter] [itemprop=headline]"),
                attr(doc, "[itemprop=dateModified]", "content"));
    }

    @Override String image(String url) {
        return cover(url, "i1-static.jjwxc.net",
                "i2-static.jjwxc.net", "i3-static.jjwxc.net", "i4-static.jjwxc.net",
                "i5-static.jjwxc.net", "i6-static.jjwxc.net", "i7-static.jjwxc.net",
                "i8-static.jjwxc.net", "i9-static.jjwxc.net", "static.jjwxc.net");
    }
}
